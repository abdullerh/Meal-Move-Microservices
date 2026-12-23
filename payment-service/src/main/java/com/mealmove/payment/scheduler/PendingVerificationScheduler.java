package com.mealmove.payment.scheduler;

import com.mealmove.payment.config.PaymentProperties;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.service.PaystackClient;
import com.mealmove.payment.service.WebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;

/**
 * Finds PENDING attempts whose {@code initialized_at} is older than
 * {@code mealmove.payment.reverify-after} (default 3m) and re-verifies them via Paystack
 * using the same code path the webhook uses. Protects against a dropped webhook.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingVerificationScheduler {

    private static final int BATCH_SIZE = 50;

    private final PaymentAttemptRepository attempts;
    private final PaystackClient paystack;
    private final WebhookService webhookService;
    private final PaymentProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${mealmove.payment.reverify-sweep-interval}")
    public void sweep() {
        List<PaymentAttempt> stale = attempts.findByStatusInitializedBefore(
                AttemptStatus.PENDING,
                clock.instant().minus(properties.reverifyAfter()),
                PageRequest.of(0, BATCH_SIZE));
        if (stale.isEmpty()) return;
        log.info("Reverifying {} stale PENDING attempt(s) with Paystack", stale.size());
        for (PaymentAttempt attempt : stale) {
            try {
                PaystackClient.VerifyResponse verify = paystack.verify(attempt.getReference());
                webhookService.applyVerificationResult(attempt.getReference(), verify);
            } catch (Exception ex) {
                log.warn("Reverify failed for reference {}: {}", attempt.getReference(), ex.getMessage());
            }
        }
    }
}
