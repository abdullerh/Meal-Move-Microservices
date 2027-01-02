package com.mealmove.payment.service;

import com.mealmove.payment.config.PaymentProperties;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.util.Optional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock PaymentAttemptRepository attempts;
    @Mock OrderServiceClient orderServiceClient;
    @Mock PaystackClient paystack;
    @Mock com.mealmove.payment.repository.RestaurantPayoutAccountRepository payoutAccounts;
    @Mock com.mealmove.payment.repository.RestaurantPayoutLockRepository restaurantLocks;
    @Mock FeeSettingsService feeSettingsService;
    @Mock VendorDebtService vendorDebtService;

    private final PaymentProperties properties = new PaymentProperties(
            Duration.ofMinutes(2), Duration.ofMinutes(5), Duration.ofMinutes(2),
            Duration.ofMinutes(2), Duration.ofHours(48), Duration.ofSeconds(60), 60_000L);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);

    private PaymentService service;

    @BeforeEach
    void setUp() {
        service = new PaymentService(attempts, orderServiceClient, paystack,
                payoutAccounts, restaurantLocks, feeSettingsService, new SplitCalculator(),
                vendorDebtService, properties, clock);
        // Self-proxy stands in for the Spring AOP proxy: initialize() calls self.reuse... etc.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    // --- naira -> kobo conversion ---

    @Test
    void naira_to_kobo_exact_for_whole_naira() {
        assertEquals(500_000L, PaymentService.toKoboExact(new BigDecimal("5000.00")));
    }

    @Test
    void naira_to_kobo_exact_for_two_decimal_naira() {
        assertEquals(1_234_56L, PaymentService.toKoboExact(new BigDecimal("1234.56")));
    }

    @Test
    void naira_to_kobo_fails_loudly_on_fractional_kobo() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> PaymentService.toKoboExact(new BigDecimal("12.345")));
        assertTrue(ex.getMessage().contains("whole kobo"));
    }

    @Test
    void naira_to_kobo_fails_on_null_total() {
        assertThrows(IllegalStateException.class, () -> PaymentService.toKoboExact(null));
    }

    // --- reusePendingIfFresh rule ---

    @Test
    void reuse_rejects_when_amount_does_not_match_current_total() {
        UUID orderId = UUID.randomUUID();
        PaymentAttempt stale = PaymentAttempt.builder()
                .status(AttemptStatus.PENDING)
                .amountKobo(500_000L)
                .authorizationUrl("http://fake/checkout")
                .initializedAt(clock.instant().minusSeconds(60))
                .build();
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class))).thenReturn(List.of(stale));

        // Current total changed from 5000 NGN (500000 kobo) to 6000 NGN (600000 kobo).
        PaymentAttempt reused = service.reusePendingIfFresh(orderId, 600_000L, clock.instant());
        assertNull(reused, "reuse must be refused when order total changed");
    }

    @Test
    void reuse_accepts_when_amount_matches_and_window_is_open() {
        UUID orderId = UUID.randomUUID();
        PaymentAttempt fresh = PaymentAttempt.builder()
                .status(AttemptStatus.PENDING)
                .amountKobo(500_000L)
                .authorizationUrl("http://fake/checkout")
                .initializedAt(clock.instant().minusSeconds(60))
                .build();
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class))).thenReturn(List.of(fresh));

        PaymentAttempt reused = service.reusePendingIfFresh(orderId, 500_000L, clock.instant());
        assertSame(fresh, reused);
    }

    @Test
    void reuse_rejects_when_pending_older_than_window() {
        UUID orderId = UUID.randomUUID();
        PaymentAttempt stale = PaymentAttempt.builder()
                .status(AttemptStatus.PENDING)
                .amountKobo(500_000L)
                .authorizationUrl("http://fake/checkout")
                .initializedAt(clock.instant().minus(Duration.ofMinutes(6)))
                .build();
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class))).thenReturn(List.of(stale));
        assertNull(service.reusePendingIfFresh(orderId, 500_000L, clock.instant()));
    }

    @Test
    void reuse_rejects_when_winner_still_in_flight_no_authorization_url() {
        UUID orderId = UUID.randomUUID();
        PaymentAttempt inflight = PaymentAttempt.builder()
                .status(AttemptStatus.PENDING)
                .amountKobo(500_000L)
                .authorizationUrl(null)
                .initializedAt(clock.instant().minusSeconds(1))
                .build();
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class))).thenReturn(List.of(inflight));
        assertNull(service.reusePendingIfFresh(orderId, 500_000L, clock.instant()));
    }

    // --- planAndReserveNewAttempt persists the split ---

    @Test
    void plan_and_reserve_new_attempt_persists_subaccount_charge_estimated_fee_and_carry_over() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        OrderView order = new OrderView(orderId, customerId, restaurantId,
                "AWAITING_PAYMENT", "AWAITING",
                new BigDecimal("500.00"), new BigDecimal("0.00"), new BigDecimal("200.00"),
                new BigDecimal("10000.00"),
                clock.instant().plus(Duration.ofMinutes(20)));
        stubPrimary(restaurantId, "ACCT_live");
        stubDefaultFeeSettings();
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class))).thenReturn(List.of());
        when(attempts.maxAttemptNoForOrder(orderId)).thenReturn(0);
        when(attempts.saveAndFlush(any(PaymentAttempt.class))).thenAnswer(inv -> inv.getArgument(0));
        when(vendorDebtService.plan(eq(restaurantId), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(VendorDebtService.PlanResult.empty());

        PaymentService.ReservationOutcome outcome = service.planAndReserveNewAttempt(
                order, customerId, 1_000_000L, clock.instant());

        PaymentAttempt saved = outcome.row();
        assertEquals("ACCT_live", saved.getSubaccountCode());
        assertEquals(1, saved.getAttemptNo());
        assertEquals("MM-" + orderId + "-1", saved.getReference());
        // The planner was consulted and recorded a no-op plan.
        org.mockito.Mockito.verify(vendorDebtService).recordReservations(
                org.mockito.ArgumentMatchers.eq(saved.getId()), any());
        // transactionChargeKobo = platformShare (70_000) + halfFee (= SplitCalculator-decided).
        assertTrue(saved.getTransactionChargeKobo() >= 70_000L);
    }

    @Test
    void plan_and_reserve_post_lock_pending_recheck_returns_concurrent_winner() {
        // A second initialize for the same order that queued behind the lock must hand
        // back the first attempt rather than plan another slice.
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        OrderView order = new OrderView(orderId, customerId, restaurantId,
                "AWAITING_PAYMENT", "AWAITING",
                new BigDecimal("500.00"), new BigDecimal("0.00"), new BigDecimal("200.00"),
                new BigDecimal("10000.00"),
                clock.instant().plus(Duration.ofMinutes(20)));
        PaymentAttempt winner = PaymentAttempt.builder()
                .id(UUID.randomUUID())
                .orderId(orderId)
                .status(AttemptStatus.PENDING)
                .amountKobo(1_000_000L)
                .initializedAt(clock.instant().minusSeconds(1))
                .authorizationUrl("http://fake/checkout")
                .reference("MM-" + orderId + "-1")
                .build();
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class))).thenReturn(List.of(winner));

        PaymentService.ReservationOutcome outcome = service.planAndReserveNewAttempt(
                order, customerId, 1_000_000L, clock.instant());

        assertTrue(outcome.concurrentWinner(), "losing attempt must be flagged concurrent");
        assertSame(winner, outcome.row());
        // No planner call - the winner already owns the slice.
        org.mockito.Mockito.verifyNoInteractions(vendorDebtService);
        org.mockito.Mockito.verify(attempts, org.mockito.Mockito.never())
                .saveAndFlush(any(PaymentAttempt.class));
    }

    @Test
    void plan_and_reserve_saves_non_zero_carry_over_when_split_cannot_cover_platform_share() {
        // Small order (₦500) but big delivery fee (₦600): platformShare + halfFee already
        // exceeds orderTotal, so transactionCharge is clamped at orderTotal and the overflow
        // lands in carryOverKobo. The planner picks no debt (no room on this order) but
        // that is fine - the test is about the clamp, not about debt recovery.
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        OrderView order = new OrderView(orderId, customerId, restaurantId,
                "AWAITING_PAYMENT", "AWAITING",
                new BigDecimal("600.00"), new BigDecimal("0.00"), new BigDecimal("0.00"),
                new BigDecimal("500.00"),
                clock.instant().plus(Duration.ofMinutes(20)));
        stubPrimary(restaurantId, "ACCT_small");
        stubDefaultFeeSettings();
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class))).thenReturn(List.of());
        when(attempts.maxAttemptNoForOrder(orderId)).thenReturn(0);
        when(attempts.saveAndFlush(any(PaymentAttempt.class))).thenAnswer(inv -> inv.getArgument(0));
        when(vendorDebtService.plan(eq(restaurantId), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(VendorDebtService.PlanResult.empty());

        PaymentService.ReservationOutcome outcome = service.planAndReserveNewAttempt(
                order, customerId, 50_000L, clock.instant());

        assertTrue(outcome.row().getCarryOverKobo() > 0L,
                "clamp overflow must be persisted as carryOverKobo");
        assertEquals(50_000L, outcome.row().getTransactionChargeKobo(),
                "transactionCharge is clamped at orderTotal");
    }

    @Test
    void release_reservations_and_fail_attempt_locks_attempt_then_restaurant_then_debts() {
        UUID attemptId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        PaymentAttempt pending = PaymentAttempt.builder()
                .id(attemptId)
                .status(AttemptStatus.PENDING)
                .build();
        when(attempts.findByIdForUpdate(attemptId)).thenReturn(Optional.of(pending));

        service.releaseReservationsAndFailAttempt(attemptId, restaurantId, "PAYSTACK_INIT_FAILED", "boom");

        // Attempt row first, then the per-restaurant lock, then the debts - the service-wide
        // lock order refund-or-attempt -> restaurant -> debts.
        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(attempts, restaurantLocks, vendorDebtService);
        inOrder.verify(attempts).findByIdForUpdate(attemptId);
        inOrder.verify(restaurantLocks).ensureRow(restaurantId);
        inOrder.verify(restaurantLocks).lock(restaurantId);
        inOrder.verify(vendorDebtService).releaseReservations(attemptId);
        assertEquals(AttemptStatus.FAILED, pending.getStatus());
        assertEquals("PAYSTACK_INIT_FAILED", pending.getFailureCode());
    }

    @Test
    void release_reservations_and_fail_attempt_is_a_noop_when_attempt_is_already_terminal() {
        UUID attemptId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        PaymentAttempt alreadyDone = PaymentAttempt.builder()
                .id(attemptId)
                .status(AttemptStatus.SUCCESS)
                .build();
        when(attempts.findByIdForUpdate(attemptId)).thenReturn(Optional.of(alreadyDone));

        service.releaseReservationsAndFailAttempt(attemptId, restaurantId, "PAYSTACK_INIT_FAILED", "boom");

        // No lock taken, no release fired; the late webhook's outcome stands.
        org.mockito.Mockito.verifyNoInteractions(restaurantLocks);
        org.mockito.Mockito.verifyNoInteractions(vendorDebtService);
        assertEquals(AttemptStatus.SUCCESS, alreadyDone.getStatus());
    }

    private void stubPrimary(UUID restaurantId, String subaccountCode) {
        com.mealmove.payment.model.RestaurantPayoutAccount primary =
                com.mealmove.payment.model.RestaurantPayoutAccount.builder()
                        .id(UUID.randomUUID())
                        .restaurantId(restaurantId)
                        .status(PayoutAccountStatus.ACTIVE)
                        .primary(true)
                        .subaccountCode(subaccountCode)
                        .build();
        when(payoutAccounts.findByRestaurantIdAndStatusAndPrimaryTrue(restaurantId,
                PayoutAccountStatus.ACTIVE)).thenReturn(Optional.of(primary));
    }

    private void stubDefaultFeeSettings() {
        com.mealmove.payment.model.PaymentFeeSettings fee =
                com.mealmove.payment.model.PaymentFeeSettings.builder()
                        .id(UUID.randomUUID())
                        .percentBps(150)
                        .flatFeeKobo(10_000L)
                        .waiveFlatBelowKobo(250_000L)
                        .capFeeKobo(200_000L)
                        .effectiveFrom(clock.instant())
                        .createdAt(clock.instant())
                        .build();
        when(feeSettingsService.loadCurrent()).thenReturn(fee);
    }

    // --- initialize payout-ready gate ---

    @Test
    void initialize_without_an_ACTIVE_primary_payout_account_returns_409_RESTAURANT_PAYOUT_NOT_READY() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        OrderView order = new OrderView(orderId, customerId, restaurantId,
                "AWAITING_PAYMENT", "AWAITING",
                new BigDecimal("500.00"), new BigDecimal("0.00"), new BigDecimal("100.00"),
                new BigDecimal("5000.00"),
                clock.instant().plus(Duration.ofMinutes(20)));
        when(orderServiceClient.fetchOrder(orderId, "Bearer t")).thenReturn(order);
        when(attempts.findLatestForOrder(eq(orderId), any(Pageable.class)))
                .thenReturn(List.of()); // no reuse candidate
        when(payoutAccounts.findByRestaurantIdAndStatusAndPrimaryTrue(restaurantId,
                PayoutAccountStatus.ACTIVE)).thenReturn(Optional.empty());

        ApiException ex = assertThrows(ApiException.class,
                () -> service.initialize(orderId, customerId, "test@example.com", "Bearer t"));
        assertEquals("RESTAURANT_PAYOUT_NOT_READY", ex.getCode());
        assertEquals(409, ex.getStatus().value());
        // No Paystack call, no attempt row.
        org.mockito.Mockito.verifyNoInteractions(paystack);
        org.mockito.Mockito.verify(attempts, org.mockito.Mockito.never())
                .save(any(PaymentAttempt.class));
    }

}
