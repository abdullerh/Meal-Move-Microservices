package com.mealmove.payment.scheduler;

import com.mealmove.payment.config.PaymentProperties;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.service.PaystackClient;
import com.mealmove.payment.service.WebhookService;
import com.mealmove.payment.service.WebhookService.ApplyMode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Two-phase sweep over attempts that might still need verification with Paystack.
 *
 * <h2>Phase A - early catch-up</h2>
 * A PENDING attempt older than {@code mealmove.payment.early-reverify-after} and still
 * inside the order's 20-min payment window gets one verify call. Only {@code success} is
 * applied (see {@link ApplyMode#EARLY_REVERIFY}); anything else leaves the attempt PENDING
 * so a slow user isn't forced into FAILED. This is the "the webhook was lost" safety net.
 *
 * <h2>Phase B - final sweep (one-shot)</h2>
 * After the window closed + {@code final-reverify-grace}, we do one final verify on each
 * remaining PENDING attempt. {@code success} triggers late recovery; anything else becomes
 * ABANDONED without publishing {@code payment-failed} (order-service has already cancelled
 * the order). The PENDING row always leaves PENDING in this same tick.
 *
 * <h2>Phase B - late recovery (back-off)</h2>
 * ABANDONED and FAILED-with-failure-code-ABANDONED attempts can still be late-success
 * recovered when Paystack confirms the charge arrived after we gave up. We re-verify at
 * {@link #RECOVERY_SLOTS} after {@code finalized_at} and then stop. Bounded by
 * {@code late-recovery-window} as a safety valve. The ladder is encoded in the repository
 * query; this constant is the single source of truth for both the code and the SQL.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingVerificationScheduler {

    private static final int BATCH_SIZE = 50;

    /**
     * Back-off slots for re-verifying an ABANDONED or FAILED-ABANDONED attempt. Kept in
     * lock-step with the four OR branches inside
     * {@link PaymentAttemptRepository#findPhaseBRecoveryCandidates}.
     */
    static final List<Duration> RECOVERY_SLOTS = List.of(
            Duration.ofMinutes(10),
            Duration.ofHours(1),
            Duration.ofHours(6),
            Duration.ofHours(24));

    private final PaymentAttemptRepository attempts;
    private final PaystackClient paystack;
    private final WebhookService webhookService;
    private final PaymentProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${mealmove.payment.reverify-sweep-interval}")
    public void sweep() {
        Instant now = clock.instant();
        Instant verifyFloor = now.minus(properties.verifyMinInterval());
        Instant earlyCutoff = now.minus(properties.earlyReverifyAfter());
        Instant windowClosedBy = now.minus(properties.finalReverifyGrace());
        Instant recoveryFloor = now.minus(properties.lateRecoveryWindow());

        List<PaymentAttempt> phaseA = attempts.findPhaseACandidates(
                now, earlyCutoff, verifyFloor, PageRequest.of(0, BATCH_SIZE));
        List<PaymentAttempt> phaseBPending = attempts.findPhaseBPendingCandidates(
                windowClosedBy, recoveryFloor, verifyFloor, PageRequest.of(0, BATCH_SIZE));
        List<PaymentAttempt> phaseBRecovery = attempts.findPhaseBRecoveryCandidates(
                now, recoveryFloor, PageRequest.of(0, BATCH_SIZE));

        if (phaseA.isEmpty() && phaseBPending.isEmpty() && phaseBRecovery.isEmpty()) return;
        log.info("Payment sweep: phaseA={} phaseB-pending={} phaseB-recovery={}",
                phaseA.size(), phaseBPending.size(), phaseBRecovery.size());

        // Phase B wins the dedupe when an attempt matches both queries - its verdict is
        // terminal, phase A would only have applied success.
        Set<UUID> phaseBIds = new HashSet<>();
        for (PaymentAttempt a : phaseBPending) phaseBIds.add(a.getId());
        for (PaymentAttempt a : phaseBRecovery) phaseBIds.add(a.getId());

        for (PaymentAttempt attempt : phaseBPending) {
            runVerify(attempt, ApplyMode.FINAL_REVERIFY);
        }
        for (PaymentAttempt attempt : phaseBRecovery) {
            runVerify(attempt, ApplyMode.FINAL_REVERIFY);
        }
        for (PaymentAttempt attempt : phaseA) {
            if (phaseBIds.contains(attempt.getId())) continue;
            runVerify(attempt, ApplyMode.EARLY_REVERIFY);
        }
    }

    private void runVerify(PaymentAttempt attempt, ApplyMode mode) {
        try {
            PaystackClient.VerifyResponse verify = paystack.verify(attempt.getReference());
            webhookService.applyVerificationResult(attempt.getReference(), verify, mode);
        } catch (ApiException ex) {
            // 422 PAYMENT_REJECTED here means Paystack says "reference not found" or similar.
            // On FINAL_REVERIFY we want to finalise it anyway; we have no verify body to apply,
            // so emulate a NOT_FOUND response via a synthetic payload.
            if (mode == ApplyMode.FINAL_REVERIFY
                    && ex.getStatus().value() == 422) {
                PaystackClient.VerifyResponse notFound = new PaystackClient.VerifyResponse(
                        0L, "not_found", attempt.getReference(),
                        attempt.getAmountKobo(), "NGN", null,
                        ex.getMessage(), null);
                try {
                    webhookService.applyVerificationResult(attempt.getReference(), notFound, mode);
                } catch (Exception inner) {
                    log.warn("Phase B finalise-not-found failed for {}: {}",
                            attempt.getReference(), inner.getMessage());
                }
                return;
            }
            log.warn("Sweep verify failed for {} ({}): {}",
                    attempt.getReference(), mode, ex.getMessage());
        } catch (Exception ex) {
            log.warn("Sweep verify unexpected error for {} ({}): {}",
                    attempt.getReference(), mode, ex.getMessage());
        }
    }
}
