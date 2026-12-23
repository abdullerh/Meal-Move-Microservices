package com.mealmove.payment.scheduler;

import com.mealmove.payment.config.PaymentProperties;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.service.PaystackClient;
import com.mealmove.payment.service.WebhookService;
import com.mealmove.payment.service.WebhookService.ApplyMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.springframework.data.domain.Pageable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Exercises the sweep orchestration: which candidates go to which phase, and that Paystack
 * 4xx during Phase B is translated into a synthetic NOT_FOUND so the attempt still finalises.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PendingVerificationSchedulerTest {

    @Mock PaymentAttemptRepository attempts;
    @Mock PaystackClient paystack;
    @Mock WebhookService webhookService;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC);
    private final PaymentProperties properties = new PaymentProperties(
            Duration.ofMinutes(2),     // windowClosingGrace
            Duration.ofMinutes(5),     // pendingReuseWindow
            Duration.ofMinutes(2),     // earlyReverifyAfter
            Duration.ofMinutes(2),     // finalReverifyGrace
            Duration.ofHours(48),      // lateRecoveryWindow
            Duration.ofSeconds(60),    // verifyMinInterval
            60_000L);

    private PendingVerificationScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new PendingVerificationScheduler(attempts, paystack, webhookService, properties, clock);
        // Default to empty lists for every phase query so Mockito-lenient tests don't NPE.
        when(attempts.findPhaseACandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of());
        when(attempts.findPhaseBPendingCandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of());
        when(attempts.findPhaseBRecoveryCandidates(any(), any(), any(Pageable.class)))
                .thenReturn(List.of());
    }

    @Test
    void phase_A_candidates_get_EARLY_REVERIFY_mode() {
        PaymentAttempt phaseA = attempt("MM-A-1", AttemptStatus.PENDING);
        when(attempts.findPhaseACandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(phaseA));
        when(paystack.verify("MM-A-1")).thenReturn(okVerify("MM-A-1"));

        scheduler.sweep();

        verify(webhookService).applyVerificationResult(eq("MM-A-1"), any(), eq(ApplyMode.EARLY_REVERIFY));
        verify(webhookService, never()).applyVerificationResult(anyString(), any(), eq(ApplyMode.FINAL_REVERIFY));
    }

    @Test
    void phase_B_pending_gets_FINAL_REVERIFY_mode() {
        PaymentAttempt phaseB = attempt("MM-B-1", AttemptStatus.PENDING);
        when(attempts.findPhaseBPendingCandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(phaseB));
        when(paystack.verify("MM-B-1")).thenReturn(okVerify("MM-B-1"));

        scheduler.sweep();

        verify(webhookService).applyVerificationResult(eq("MM-B-1"), any(), eq(ApplyMode.FINAL_REVERIFY));
        verify(webhookService, never()).applyVerificationResult(anyString(), any(), eq(ApplyMode.EARLY_REVERIFY));
    }

    @Test
    void phase_B_recovery_gets_FINAL_REVERIFY_mode() {
        // FAILED-ABANDONED attempt that hit a back-off slot. Scheduler must dispatch it
        // with FINAL_REVERIFY so late-success still wins.
        PaymentAttempt recovery = attempt("MM-R-1", AttemptStatus.FAILED);
        when(attempts.findPhaseBRecoveryCandidates(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(recovery));
        when(paystack.verify("MM-R-1")).thenReturn(okVerify("MM-R-1"));

        scheduler.sweep();

        verify(webhookService).applyVerificationResult(eq("MM-R-1"), any(), eq(ApplyMode.FINAL_REVERIFY));
    }

    @Test
    void recovery_slots_are_10m_1h_6h_24h_and_then_stop() {
        // The back-off ladder is encoded once in the scheduler and copied into the SQL.
        // Pinning it here means any change needs a conscious code edit, and the SQL stays
        // in lock-step with the four OR branches of findPhaseBRecoveryCandidates.
        assertEquals(List.of(
                        java.time.Duration.ofMinutes(10),
                        java.time.Duration.ofHours(1),
                        java.time.Duration.ofHours(6),
                        java.time.Duration.ofHours(24)),
                PendingVerificationScheduler.RECOVERY_SLOTS);
    }

    @Test
    void attempt_in_phaseA_and_phaseBPending_is_processed_only_once_as_FINAL() {
        PaymentAttempt shared = attempt("MM-S-1", AttemptStatus.PENDING);
        when(attempts.findPhaseACandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(shared));
        when(attempts.findPhaseBPendingCandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(shared));
        when(paystack.verify("MM-S-1")).thenReturn(okVerify("MM-S-1"));

        scheduler.sweep();

        verify(webhookService).applyVerificationResult(eq("MM-S-1"), any(), eq(ApplyMode.FINAL_REVERIFY));
        verify(webhookService, never()).applyVerificationResult(anyString(), any(), eq(ApplyMode.EARLY_REVERIFY));
    }

    @Test
    void phase_B_translates_paystack_4xx_into_synthetic_NOT_FOUND_verify() {
        PaymentAttempt notFound = attempt("MM-NF-1", AttemptStatus.PENDING);
        when(attempts.findPhaseBPendingCandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(notFound));
        when(paystack.verify("MM-NF-1"))
                .thenThrow(ApiException.unprocessable("PAYMENT_REJECTED",
                        "Payment could not be started. Please check your details and try again."));

        scheduler.sweep();

        ArgumentCaptor<PaystackClient.VerifyResponse> captor =
                ArgumentCaptor.forClass(PaystackClient.VerifyResponse.class);
        verify(webhookService).applyVerificationResult(eq("MM-NF-1"), captor.capture(), eq(ApplyMode.FINAL_REVERIFY));
        assertEquals("not_found", captor.getValue().status(),
                "4xx on Phase B must be fed back as status=not_found so the attempt finalises as ABANDONED");
    }

    @Test
    void phase_A_paystack_error_is_logged_and_does_not_apply() {
        PaymentAttempt phaseA = attempt("MM-A-1", AttemptStatus.PENDING);
        when(attempts.findPhaseACandidates(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(phaseA));
        when(paystack.verify("MM-A-1"))
                .thenThrow(ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE", "down"));

        scheduler.sweep();

        verifyNoInteractions(webhookService);
    }

    private PaymentAttempt attempt(String reference, AttemptStatus status) {
        return PaymentAttempt.builder()
                .id(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .customerId(UUID.randomUUID())
                .attemptNo(1)
                .reference(reference)
                .amountKobo(500_000L)
                .currency("NGN")
                .status(status)
                .initializedAt(clock.instant().minus(Duration.ofMinutes(5)))
                .build();
    }

    private PaystackClient.VerifyResponse okVerify(String ref) {
        return new PaystackClient.VerifyResponse(1L, "success", ref, 500_000L, "NGN", 7_600L, "ok", null);
    }
}
