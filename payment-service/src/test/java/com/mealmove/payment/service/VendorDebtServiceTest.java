package com.mealmove.payment.service;

import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.model.VendorDebtStatus;
import com.mealmove.payment.repository.VendorDebtRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-29T10:00:00Z"), ZoneOffset.UTC);
    private VendorDebtService service;

    private static final UUID RESTAURANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORDER      = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID REFUND     = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @BeforeEach
    void setUp() {
        service = new VendorDebtService(debts, clock);
        when(debts.save(any(VendorDebt.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void getOutstandingDebtKobo_is_pinned_to_zero_until_step_d_wires_the_planner() {
        // Step c deliberately short-circuits the split calculator's read: returning the raw
        // sum here would make the next order deduct the full debt silently (no recovery
        // row, no cap, no schedule). The planner in step d replaces this.
        assertThat(service.getOutstandingDebtKobo(RESTAURANT)).isEqualTo(0L);
        // And it must not even reach the repository - a deployment of only step c must not
        // accidentally change split math.
        verify(debts, never()).sumOutstanding(any());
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
}
