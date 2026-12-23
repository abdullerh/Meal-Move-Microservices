package com.mealmove.payment.service;

import com.mealmove.payment.config.PaymentProperties;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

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

    private final PaymentProperties properties = new PaymentProperties(
            Duration.ofMinutes(2), Duration.ofMinutes(5), Duration.ofMinutes(2),
            Duration.ofMinutes(2), Duration.ofHours(48), Duration.ofSeconds(60), 60_000L);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);

    private PaymentService service;

    @BeforeEach
    void setUp() {
        service = new PaymentService(attempts, orderServiceClient, paystack, properties, clock);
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
}
