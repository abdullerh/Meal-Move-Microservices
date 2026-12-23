package com.mealmove.payment.service;

import com.mealmove.payment.config.PaystackProperties;
import com.mealmove.payment.dto.PaymentStatusResponse;
import com.mealmove.payment.event.PaymentSucceededEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.ProcessedWebhook;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.ProcessedWebhookRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Verifies and processes a Paystack event, from either the webhook or the status endpoint.
 * Both paths run the SAME code, so a dropped webhook and the customer's post-checkout refresh
 * produce identical state transitions.
 *
 * <h2>Trust model</h2>
 * The webhook body is NEVER trusted for terminal state. After the signature check and the
 * dedupe check we always call Paystack's {@code GET /transaction/verify/{reference}} and
 * require {@code status == success}, matching amount in kobo, and {@code currency == NGN}.
 * Any mismatch moves the attempt to {@code FAILED} with
 * {@code failure_code = VERIFICATION_MISMATCH} and does NOT publish {@code payment-failed}.
 * If Paystack reported success but with the wrong amount or currency, we also set
 * {@code needs_refund = TRUE} so Part 3 can auto-refund the customer.
 *
 * <h2>Transactions</h2>
 * All Paystack HTTP happens outside any DB transaction; only the short "apply the verified
 * result" step is transactional.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WebhookService {

    private static final String HMAC_ALG = "HmacSHA512";

    private final PaystackClient paystack;
    private final PaymentAttemptRepository attempts;
    private final ProcessedWebhookRepository processedWebhooks;
    private final OutboxWriter outbox;
    private final PaystackProperties paystackProperties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    @Autowired @Lazy private WebhookService self;

    /**
     * Entry point for the Paystack webhook. Order:
     * <ol>
     *   <li>Verify HMAC signature (401 on mismatch).</li>
     *   <li>Parse body, extract {@code event} + {@code data}.</li>
     *   <li>For non-{@code charge.success} events: record the dedupe key only (nothing to apply).</li>
     *   <li>For {@code charge.success}: call Paystack verify OUTSIDE any transaction. If that
     *       fails, let the exception bubble up so the controller returns non-2xx and Paystack
     *       retries - we do NOT insert a dedupe row until we have a verified result.</li>
     *   <li>Apply the verified result inside a single transaction that also inserts the
     *       dedupe row atomically. A replay sees the dedupe row and exits before touching
     *       state; a crash between verify and apply rolls back both.</li>
     * </ol>
     * The raw body bytes are what Paystack signed, so the controller must pass them in
     * untouched.
     */
    public void handleWebhook(byte[] rawBody, String signature) {
        requireValidSignature(rawBody, signature);
        JsonNode body = parseOrReject(rawBody);
        String event = optString(body, "event", null);
        JsonNode data = body.get("data");
        if (event == null || data == null) {
            log.warn("Paystack webhook missing event/data - dropping");
            return;
        }
        String dedupeKey = dedupeKey(event, data);
        String reference = optString(data, "reference", null);
        if (reference == null) {
            log.warn("Paystack webhook (event={}) missing data.reference - dropping", event);
            return;
        }

        if (!"charge.success".equals(event)) {
            // Part 1 only processes charge.success. Later parts will consume refund.processed
            // and transfer events; they add their own dedupe-and-apply code paths. We don't
            // insert a processed_webhooks row for events we ignore - the webhook is cheap
            // and later parts need a clean slate on these dedupe keys.
            log.info("Ignoring Paystack webhook event={} (reference={})", event, reference);
            return;
        }

        // Verify OUTSIDE any transaction; the webhook's apply step inserts the dedupe row
        // and applies the result atomically. If verify throws, no dedupe row is written and
        // Paystack retries.
        PaystackClient.VerifyResponse verify = paystack.verify(reference);
        self.applyVerifiedWebhook(reference, dedupeKey, verify);
    }

    /** The status endpoint's handler: same verify path, but no dedupe row (no Paystack event). */
    public PaymentStatusResponse verifyOnDemand(String reference, UUID callerId) {
        PaymentAttempt attempt = attempts.findByReference(reference)
                .filter(a -> a.getCustomerId().equals(callerId))
                .orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND",
                        "Payment attempt not found or not yours"));
        if (attempt.getStatus() != AttemptStatus.PENDING) {
            return toStatus(attempt);
        }
        PaystackClient.VerifyResponse verify = paystack.verify(reference);
        self.applyVerificationResult(reference, verify);
        PaymentAttempt refreshed = attempts.findByReference(reference).orElse(attempt);
        return toStatus(refreshed);
    }

    /** Webhook path: dedupe-insert and apply in ONE transaction so a crash rolls both back. */
    @Transactional
    public void applyVerifiedWebhook(String reference, String dedupeKey, PaystackClient.VerifyResponse verify) {
        if (processedWebhooks.existsByDedupeKey(dedupeKey)) {
            log.info("Duplicate Paystack webhook {} - skipping", dedupeKey);
            return;
        }
        try {
            processedWebhooks.save(ProcessedWebhook.builder().dedupeKey(dedupeKey).build());
        } catch (DataIntegrityViolationException raced) {
            log.info("Duplicate Paystack webhook {} (raced) - skipping", dedupeKey);
            return;
        }
        applyInternal(reference, verify);
    }

    /** Status-endpoint and scheduler path: no dedupe row (no Paystack event to dedupe). */
    @Transactional
    public void applyVerificationResult(String reference, PaystackClient.VerifyResponse verify) {
        applyInternal(reference, verify);
    }

    private void applyInternal(String reference, PaystackClient.VerifyResponse verify) {
        PaymentAttempt attempt = attempts.findByReference(reference).orElse(null);
        if (attempt == null) {
            log.warn("Verification for unknown reference {} - ignoring", reference);
            return;
        }
        if (attempt.getStatus() != AttemptStatus.PENDING) {
            log.info("Attempt {} is already {}; verification is a no-op", reference, attempt.getStatus());
            return;
        }

        boolean paystackSaysSuccess = "success".equalsIgnoreCase(verify.status());
        boolean amountMatches = verify.amount() == attempt.getAmountKobo();
        boolean currencyMatches = "NGN".equalsIgnoreCase(verify.currency());

        // Record what Paystack actually charged us. On mismatch we still keep the fee for audit.
        if (verify.fees() != null) attempt.setPaystackFeeKobo(verify.fees());
        attempt.setFinalizedAt(clock.instant());

        if (paystackSaysSuccess && amountMatches && currencyMatches) {
            attempt.setStatus(AttemptStatus.SUCCESS);
            try {
                attempts.save(attempt);
            } catch (DataIntegrityViolationException dup) {
                // The partial unique index on (order_id) WHERE status=SUCCESS fired: a prior
                // attempt for this order already succeeded. This is a double-charge; mark
                // ourselves accordingly and do NOT publish another payment-succeeded.
                attempt.setStatus(AttemptStatus.REFUNDED_DOUBLE_CHARGE);
                attempt.setNeedsRefund(true);
                attempt.setFailureCode("DOUBLE_CHARGE");
                attempt.setFailureMessage("Another attempt for this order already succeeded");
                attempts.save(attempt);
                log.warn("Double-charge detected on reference {}: scheduling refund in Part 3", reference);
                return;
            }
            BigDecimal naira = BigDecimal.valueOf(attempt.getAmountKobo())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.UNNECESSARY);
            outbox.write("payment-succeeded", "Order", attempt.getOrderId().toString(),
                    new PaymentSucceededEvent(attempt.getOrderId(), attempt.getReference(),
                            naira, clock.instant()));
            log.info("Payment verified on reference {} (order {})", reference, attempt.getOrderId());
            return;
        }

        if (paystackSaysSuccess) {
            // Paystack says success but amount or currency doesn't match ours - the customer
            // has paid, but not the right amount. Mark NEEDS_REFUND so Part 3 refunds them
            // automatically. Do not publish payment-failed.
            attempt.setStatus(AttemptStatus.FAILED);
            attempt.setFailureCode("VERIFICATION_MISMATCH");
            attempt.setFailureMessage(String.format(
                    "Paystack verify returned success with amount=%d currency=%s (expected %d NGN)",
                    verify.amount(), verify.currency(), attempt.getAmountKobo()));
            attempt.setNeedsRefund(true);
            attempts.save(attempt);
            log.warn("Verification mismatch (paystack=success) on reference {}: expected={} kobo NGN, got {} kobo {}. Marked NEEDS_REFUND for Part 3.",
                    reference, attempt.getAmountKobo(), verify.amount(), verify.currency());
            return;
        }

        // Paystack says anything other than success (failed/abandoned/...). Mark FAILED and
        // publish payment-failed so order-service records the attempt (per user instruction,
        // order-service will update payment_status without cancelling the order).
        attempt.setStatus(AttemptStatus.FAILED);
        attempt.setFailureCode(verify.status() == null ? "UNKNOWN" : verify.status().toUpperCase());
        attempt.setFailureMessage(verify.gateway_response());
        attempts.save(attempt);
        outbox.write("payment-failed", "Order", attempt.getOrderId().toString(),
                new com.mealmove.payment.event.PaymentFailedEvent(
                        attempt.getOrderId(),
                        verify.gateway_response() == null ? verify.status() : verify.gateway_response(),
                        clock.instant()));
        log.info("Payment attempt {} failed at Paystack: status={} message={}",
                reference, verify.status(), verify.gateway_response());
    }

    /** Package-private: exposed for unit tests of the dedupe-key fallback. */
    static String dedupeKeyForTest(String event, JsonNode data) {
        return dedupeKey(event, data);
    }

    private void requireValidSignature(byte[] rawBody, String signature) {
        if (signature == null || signature.isBlank()) {
            log.warn("Paystack webhook missing x-paystack-signature header");
            throw ApiException.unauthorized("INVALID_SIGNATURE", "Signature verification failed");
        }
        String expected;
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(paystackProperties.secretKey().getBytes(StandardCharsets.UTF_8), HMAC_ALG));
            byte[] digest = mac.doFinal(rawBody);
            expected = hex(digest);
        } catch (Exception ex) {
            log.error("Failed to compute HMAC for Paystack webhook", ex);
            throw ApiException.unauthorized("INVALID_SIGNATURE", "Signature verification failed");
        }
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8))) {
            log.warn("Paystack webhook signature mismatch");
            throw ApiException.unauthorized("INVALID_SIGNATURE", "Signature verification failed");
        }
    }

    private JsonNode parseOrReject(byte[] rawBody) {
        try {
            return objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            log.warn("Paystack webhook body was not valid JSON");
            throw ApiException.badRequest("MALFORMED_WEBHOOK", "Webhook body is not valid JSON");
        }
    }

    /** {@code event + ":" + data.id}; falls back to {@code event + ":ref:" + reference}. */
    private static String dedupeKey(String event, JsonNode data) {
        JsonNode id = data.get("id");
        if (id != null && !id.isNull()) {
            return event + ":" + id.asText();
        }
        String ref = optString(data, "reference", "unknown");
        return event + ":ref:" + ref;
    }

    private static String optString(JsonNode node, String field, String fallback) {
        JsonNode value = node == null ? null : node.get(field);
        return (value == null || value.isNull()) ? fallback : value.asText();
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private PaymentStatusResponse toStatus(PaymentAttempt a) {
        return new PaymentStatusResponse(a.getId(), a.getReference(), a.getStatus(),
                a.getAmountKobo(), a.getPaystackFeeKobo(), a.getFinalizedAt(), a.getFailureCode());
    }
}
