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
                payoutAccounts, feeSettingsService, new SplitCalculator(), vendorDebtService,
                properties, clock);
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

    // --- reserveNewAttempt persists the split ---

    @Test
    void reserve_new_attempt_persists_subaccount_charge_estimated_fee_and_carry_over() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        when(attempts.maxAttemptNoForOrder(orderId)).thenReturn(0);
        when(attempts.save(any(PaymentAttempt.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentService.SplitPayload split = new PaymentService.SplitPayload(
                "ACCT_live", 72_500L, 25_000L, 0L);
        PaymentService.ReservationOutcome outcome = service.reserveNewAttempt(
                orderId, customerId, 1_000_000L, clock.instant(),
                clock.instant().plus(Duration.ofMinutes(20)), split);

        PaymentAttempt saved = outcome.row();
        assertEquals("ACCT_live", saved.getSubaccountCode());
        assertEquals(72_500L, saved.getTransactionChargeKobo());
        assertEquals(25_000L, saved.getEstimatedFeeKobo());
        assertEquals(0L, saved.getCarryOverKobo());
        assertEquals(1, saved.getAttemptNo());
        assertEquals("MM-" + orderId + "-1", saved.getReference());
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

    @Test
    void reserve_new_attempt_persists_carry_over_when_desired_charge_exceeds_order_total() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        when(attempts.maxAttemptNoForOrder(orderId)).thenReturn(0);
        when(attempts.save(any(PaymentAttempt.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentService.SplitPayload split = new PaymentService.SplitPayload(
                "ACCT_small", 50_000L, 750L, 40_375L);
        PaymentService.ReservationOutcome outcome = service.reserveNewAttempt(
                orderId, customerId, 50_000L, clock.instant(),
                clock.instant().plus(Duration.ofMinutes(20)), split);
        assertEquals(40_375L, outcome.row().getCarryOverKobo());
    }
}
