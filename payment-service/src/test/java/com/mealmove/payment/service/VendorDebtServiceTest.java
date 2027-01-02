package com.mealmove.payment.service;

import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.model.VendorDebtRecovery;
import com.mealmove.payment.model.VendorDebtRecoveryStatus;
import com.mealmove.payment.model.VendorDebtSpeedup;
import com.mealmove.payment.model.VendorDebtStatus;
import com.mealmove.payment.repository.VendorDebtRecoveryRepository;
import com.mealmove.payment.repository.VendorDebtRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VendorDebtServiceTest {

    @Mock VendorDebtRepository debts;
    @Mock VendorDebtRecoveryRepository recoveries;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-29T10:00:00Z"), ZoneOffset.UTC);
    private VendorDebtService service;

    private static final UUID RESTAURANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORDER      = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID REFUND     = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @BeforeEach
    void setUp() {
        service = new VendorDebtService(debts, recoveries, clock);
        when(debts.save(any(VendorDebt.class))).thenAnswer(i -> i.getArgument(0));
        when(recoveries.save(any(VendorDebtRecovery.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void recordAwaitingRefund_creates_a_fresh_row_when_the_refund_has_no_prior_debt() {
        when(debts.findByRefundId(REFUND)).thenReturn(Optional.empty());

        VendorDebt debt = service.recordAwaitingRefund(RESTAURANT, ORDER, REFUND,
                490_838L, RefundReason.VENDOR_REJECTION);

        assertThat(debt.getStatus()).isEqualTo(VendorDebtStatus.AWAITING_REFUND);
        assertThat(debt.getOriginalKobo()).isEqualTo(490_838L);
        assertThat(debt.getOutstandingKobo()).isEqualTo(490_838L);
        assertThat(debt.getReservedKobo()).isZero();
        assertThat(debt.getInstallmentIndex()).isZero();
    }

    @Test
    void recordAwaitingRefund_is_idempotent_on_replay() {
        VendorDebt existing = VendorDebt.builder()
                .id(UUID.randomUUID())
                .refundId(REFUND)
                .status(VendorDebtStatus.AWAITING_REFUND)
                .build();
        when(debts.findByRefundId(REFUND)).thenReturn(Optional.of(existing));

        VendorDebt result = service.recordAwaitingRefund(RESTAURANT, ORDER, REFUND,
                490_838L, RefundReason.VENDOR_REJECTION);

        assertThat(result).isSameAs(existing);
        verify(debts, never()).save(any());
    }

    @Test
    void activateOnRefundSucceeded_flips_awaiting_to_open() {
        VendorDebt waiting = VendorDebt.builder()
                .id(UUID.randomUUID())
                .refundId(REFUND)
                .status(VendorDebtStatus.AWAITING_REFUND)
                .outstandingKobo(490_838L)
                .build();
        when(debts.findByRefundId(REFUND)).thenReturn(Optional.of(waiting));

        service.activateOnRefundSucceeded(REFUND);

        assertThat(waiting.getStatus()).isEqualTo(VendorDebtStatus.OPEN);
    }

    @Test
    void cancelOnRefundFailed_zeroes_outstanding_and_marks_cancelled() {
        VendorDebt waiting = VendorDebt.builder()
                .id(UUID.randomUUID())
                .refundId(REFUND)
                .status(VendorDebtStatus.AWAITING_REFUND)
                .outstandingKobo(490_838L)
                .build();
        when(debts.findByRefundId(REFUND)).thenReturn(Optional.of(waiting));

        service.cancelOnRefundFailed(REFUND);

        assertThat(waiting.getStatus()).isEqualTo(VendorDebtStatus.CANCELLED);
        assertThat(waiting.getOutstandingKobo()).isZero();
        assertThat(waiting.getFinalizedAt()).isEqualTo(clock.instant());
    }

    @Test
    void activateOnRefundSucceeded_is_a_noop_when_no_debt_was_recorded() {
        // DOUBLE_CHARGE / MISMATCH reasons don't create a debt row, so the activation call
        // on refund.processed must not throw.
        when(debts.findByRefundId(REFUND)).thenReturn(Optional.empty());
        service.activateOnRefundSucceeded(REFUND);
        verify(debts, never()).save(any());
    }

    // ====================================================================
    // Step d - reservation planner
    // ====================================================================

    @Test
    void plan_default_schedule_picks_30_percent_of_original_on_first_order() {
        VendorDebt d = openDebt(490_838L, null, (short) 0, 0L);
        when(debts.findLiveByRestaurant(RESTAURANT)).thenReturn(List.of(d));

        VendorDebtService.PlanResult plan = service.plan(RESTAURANT, 1_000_000L);

        // 30% of 490_838 half-up = 147_251
        assertThat(plan.totalDebtKobo()).isEqualTo(147_251L);
        assertThat(plan.slices()).hasSize(1);
        assertThat(plan.slices().get(0).debtId()).isEqualTo(d.getId());
    }

    @Test
    void plan_HALF_speedup_picks_half_of_original() {
        // 50% of 490_838 half-up = 245_419, regardless of installmentIndex.
        VendorDebt d = openDebt(490_838L, VendorDebtSpeedup.HALF, (short) 0, 0L);
        when(debts.findLiveByRestaurant(RESTAURANT)).thenReturn(List.of(d));

        VendorDebtService.PlanResult plan = service.plan(RESTAURANT, 1_000_000L);

        assertThat(plan.totalDebtKobo()).isEqualTo(245_419L);
    }

    @Test
    void plan_FULL_speedup_sweeps_the_whole_original_amount_when_available() {
        VendorDebt d = openDebt(490_838L, VendorDebtSpeedup.FULL, (short) 0, 0L);
        when(debts.findLiveByRestaurant(RESTAURANT)).thenReturn(List.of(d));

        VendorDebtService.PlanResult plan = service.plan(RESTAURANT, 1_000_000L);

        assertThat(plan.totalDebtKobo()).isEqualTo(490_838L);
    }

    @Test
    void plan_slice_is_capped_at_available_outstanding_minus_reserved() {
        // Outstanding 100_000, reserved 90_000 (another in-flight attempt). Default 30%
        // of the original 490_838 = 147_251, but only 10_000 is available.
        VendorDebt d = openDebt(490_838L, null, (short) 0, 0L);
        d.setOutstandingKobo(100_000L);
        d.setReservedKobo(90_000L);
        when(debts.findLiveByRestaurant(RESTAURANT)).thenReturn(List.of(d));

        VendorDebtService.PlanResult plan = service.plan(RESTAURANT, 1_000_000L);

        assertThat(plan.totalDebtKobo()).isEqualTo(10_000L);
    }

    @Test
    void plan_slice_is_capped_at_the_vendor_share_cushion() {
        VendorDebt d = openDebt(490_838L, null, (short) 0, 0L);
        when(debts.findLiveByRestaurant(RESTAURANT)).thenReturn(List.of(d));

        // Default slice would be 147_251, but the vendor only has 50_000 kobo worth of
        // share to spare on this order.
        VendorDebtService.PlanResult plan = service.plan(RESTAURANT, 50_000L);

        assertThat(plan.totalDebtKobo()).isEqualTo(50_000L);
    }

    @Test
    void plan_skips_restaurants_with_no_room_on_this_order() {
        VendorDebt d = openDebt(490_838L, null, (short) 0, 0L);
        when(debts.findLiveByRestaurant(RESTAURANT)).thenReturn(List.of(d));

        VendorDebtService.PlanResult plan = service.plan(RESTAURANT, 0L);

        assertThat(plan.totalDebtKobo()).isZero();
        assertThat(plan.slices()).isEmpty();
    }

    @Test
    void two_sequential_plan_calls_never_exceed_the_debts_available_amount() {
        // Simulates the per-restaurant lock: two initializes for different orders at the
        // same restaurant cannot both plan the same slice. The second call sees the first
        // call's reserved_kobo.
        VendorDebt d = openDebt(490_838L, null, (short) 0, 0L);
        when(debts.findLiveByRestaurant(RESTAURANT)).thenReturn(List.of(d));
        when(debts.findByIdForUpdate(d.getId())).thenReturn(Optional.of(d));

        VendorDebtService.PlanResult first = service.plan(RESTAURANT, 1_000_000L);
        service.recordReservations(UUID.randomUUID(), first);
        VendorDebtService.PlanResult second = service.plan(RESTAURANT, 1_000_000L);
        service.recordReservations(UUID.randomUUID(), second);

        // 30% + 30% = 60% of 490_838 = 294_502, well under outstanding.
        assertThat(first.totalDebtKobo() + second.totalDebtKobo()).isEqualTo(294_502L);
        assertThat(first.totalDebtKobo() + second.totalDebtKobo()).isLessThanOrEqualTo(d.getOutstandingKobo());
        assertThat(d.getReservedKobo()).isEqualTo(294_502L);
        assertThat(d.getInstallmentIndex()).isEqualTo((short) 2);
    }

    @Test
    void recordReservations_writes_one_RESERVED_row_and_advances_the_schedule() {
        VendorDebt d = openDebt(490_838L, null, (short) 0, 0L);
        when(debts.findByIdForUpdate(d.getId())).thenReturn(Optional.of(d));

        VendorDebtService.PlanResult plan = new VendorDebtService.PlanResult(
                List.of(new VendorDebtService.Slice(d.getId(), 147_251L)), 147_251L);
        UUID attemptId = UUID.randomUUID();
        service.recordReservations(attemptId, plan);

        ArgumentCaptor<VendorDebtRecovery> rec = ArgumentCaptor.forClass(VendorDebtRecovery.class);
        verify(recoveries).save(rec.capture());
        assertThat(rec.getValue().getStatus()).isEqualTo(VendorDebtRecoveryStatus.RESERVED);
        assertThat(rec.getValue().getAmountKobo()).isEqualTo(147_251L);
        assertThat(rec.getValue().getInstallmentIndex()).isZero(); // recorded BEFORE bump
        assertThat(rec.getValue().getPaymentAttemptId()).isEqualTo(attemptId);
        assertThat(d.getReservedKobo()).isEqualTo(147_251L);
        assertThat(d.getInstallmentIndex()).isEqualTo((short) 1);
    }

    @Test
    void releaseReservations_moves_RESERVED_rows_to_RELEASED_and_rewinds_counters() {
        VendorDebt d = openDebt(490_838L, null, (short) 1, 147_251L);
        UUID attemptId = UUID.randomUUID();
        VendorDebtRecovery row = VendorDebtRecovery.builder()
                .id(UUID.randomUUID())
                .vendorDebtId(d.getId())
                .paymentAttemptId(attemptId)
                .amountKobo(147_251L)
                .installmentIndex((short) 0)
                .status(VendorDebtRecoveryStatus.RESERVED)
                .createdAt(clock.instant())
                .updatedAt(clock.instant())
                .build();
        when(recoveries.findLiveByAttempt(attemptId)).thenReturn(List.of(row));
        when(debts.findByIdForUpdate(d.getId())).thenReturn(Optional.of(d));

        service.releaseReservations(attemptId);

        assertThat(row.getStatus()).isEqualTo(VendorDebtRecoveryStatus.RELEASED);
        assertThat(row.getFinalizedAt()).isEqualTo(clock.instant());
        assertThat(d.getReservedKobo()).isZero();
        assertThat(d.getInstallmentIndex()).isZero();
    }

    private VendorDebt openDebt(long originalKobo, VendorDebtSpeedup speedup,
                                 short installmentIndex, long reservedKobo) {
        return VendorDebt.builder()
                .id(UUID.randomUUID())
                .restaurantId(RESTAURANT)
                .orderId(ORDER)
                .status(VendorDebtStatus.OPEN)
                .originalKobo(originalKobo)
                .outstandingKobo(originalKobo)
                .reservedKobo(reservedKobo)
                .installmentIndex(installmentIndex)
                .speedup(speedup)
                .createdAt(clock.instant())
                .updatedAt(clock.instant())
                .build();
    }
}
