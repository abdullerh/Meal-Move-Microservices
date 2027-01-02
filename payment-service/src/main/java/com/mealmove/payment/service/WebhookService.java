package com.mealmove.payment.service;

import com.mealmove.payment.config.PaystackProperties;
import com.mealmove.payment.dto.PaymentStatusResponse;
import com.mealmove.payment.event.PaymentFailedEvent;
import com.mealmove.payment.event.PaymentSucceededEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.ProcessedWebhook;
import com.mealmove.payment.model.Refund;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.ProcessedWebhookRepository;
import com.mealmove.payment.repository.RefundRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
 * Verifies and processes a Paystack event, from either the webhook, the status endpoint,
 * or the two scheduler phases. All four use {@link #applyInternal} so the state machine
 * is one place, not four.
 *
 * <h2>Trust model</h2>
 * The webhook body is NEVER trusted for terminal state. After the signature check and the
 * dedupe check we always call Paystack's {@code GET /transaction/verify/{reference}} and
 * require {@code status == success}, the matching amount in kobo, and {@code currency == NGN}.
 * The amount/currency check fires on EVERY success-applying path (fresh, late and replay),
 * so {@code VERIFICATION_MISMATCH} can never become SUCCESS.
 *
 * <h2>Late success</h2>
 * A charge.success arriving on an attempt already marked FAILED or ABANDONED (premature
 * verdict by the scheduler, lost webhook) is never a no-op: the attempt is recovered to
 * SUCCESS and {@code payment-succeeded} is published. Order-service's existing
 * {@code markPaid → requestLatePaymentRefund} branch handles orders that have since been
 * cancelled; payment-service itself does not fetch the order on this path.
 *
 * <h2>Duplicate SUCCESS</h2>
 * The partial unique index {@code ux_payment_attempts_one_success_per_order} is enforced
 * by two mechanisms, both used together:
 * <ol>
 *   <li><b>Pre-check inside the apply tx.</b> If another SUCCESS for this order already
 *       exists, the attempt is recorded as {@code PAID_NEEDS_REFUND + needs_refund=true}
 *       in the same tx; the index never fires. No second {@code payment-succeeded}.</li>
 *   <li><b>Race fallback.</b> If a concurrent writer inserts the winning SUCCESS between
 *       our pre-check and our flush, the index fires. The main tx is poisoned (Postgres
 *       won't accept more writes), so the apply row is re-recorded in a REQUIRES_NEW
 *       transaction and the main tx is marked rollback-only. The fallback is idempotent.</li>
 * </ol>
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
    private final RefundRepository refunds;
    private final RefundService refundService;
    private final VendorDebtLedger ledger;
    @Autowired @Lazy private WebhookService self;

    /** Context the apply step runs under; controls which transitions are legal. */
    public enum ApplyMode {
        /**
         * Paystack webhook (or the on-demand status endpoint). Applies success, publishes
         * payment-failed on real failures, leaves non-terminal responses as PENDING.
         */
        WEBHOOK,
        /**
         * Scheduler Phase A, while the order's payment window is still open. Applies ONLY
         * success - any non-success response leaves the attempt PENDING. No events on
         * failure/abandoned responses here; webhook or Phase B will finalise.
         */
        EARLY_REVERIFY,
        /**
         * Scheduler Phase B, after the window closed + grace. One final verify: success
         * is applied (late recovery), everything else becomes ABANDONED with no
         * payment-failed event (order-service has already cancelled the order).
         */
        FINAL_REVERIFY
    }

    /**
     * Entry point for the Paystack webhook. Signature → parse → verify Paystack → apply in
     * a short tx that also inserts the dedupe row atomically. If verify throws, no dedupe
     * row is written and Paystack retries.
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

        // Refund events key off data.id, not data.reference. Route them first so the
        // reference-check below doesn't drop them.
        if ("refund.processed".equals(event) || "refund.failed".equals(event)) {
            self.applyRefundWebhook(event, dedupeKey, data);
            return;
        }

        String reference = optString(data, "reference", null);
        if (reference == null) {
            log.warn("Paystack webhook (event={}) missing data.reference - dropping", event);
            return;
        }

        if (!"charge.success".equals(event)) {
            // Transfer events land here in Part 4. We don't insert a processed_webhooks row
            // for events we ignore - the webhook is cheap and later parts need a clean slate.
            log.info("Ignoring Paystack webhook event={} (reference={})", event, reference);
            return;
        }

        PaystackClient.VerifyResponse verify = paystack.verify(reference);
        self.applyVerifiedWebhook(reference, dedupeKey, verify);
    }

    /**
     * Refund webhook handler. Looks up the refund by {@code paystack_refund_id} (what we
     * stored when the refund went PROCESSING); trusts the signed event's status to flip the
     * row to {@code REFUNDED} or {@code FAILED}. Dedupe row goes in the same tx as the
     * state transition so a crash rolls both back and Paystack's retry comes through again.
     */
    @Transactional
    public void applyRefundWebhook(String event, String dedupeKey, JsonNode data) {
        if (processedWebhooks.existsByDedupeKey(dedupeKey)) {
            log.info("Duplicate Paystack refund webhook {} - skipping", dedupeKey);
            return;
        }
        try {
            processedWebhooks.save(ProcessedWebhook.builder().dedupeKey(dedupeKey).build());
        } catch (DataIntegrityViolationException raced) {
            log.info("Duplicate Paystack refund webhook {} (raced) - skipping", dedupeKey);
            return;
        }
        String paystackRefundId = optString(data, "id", null);
        if (paystackRefundId == null) {
            log.warn("Refund webhook {} missing data.id - dropping", event);
            return;
        }
        String txnRef = optString(data, "transaction_reference", null);
        Refund refund = resolveRefundForWebhook(event, paystackRefundId, txnRef);
        if (refund == null) {
            log.warn("Refund webhook {} id={} tx_ref={} - no matching refund row",
                    event, paystackRefundId, txnRef);
            return;
        }
        if (refund.getStatus().isTerminal()) {
            log.info("Refund {} already {}; refund webhook {} is a replay",
                    refund.getId(), refund.getStatus(), event);
            return;
        }
        if ("refund.processed".equals(event)) {
            long webhookAmount = optLong(data, "amount", -1L);
            if (webhookAmount != refund.getAmountKobo()) {
                // Don't apply - amounts don't line up. Step g raises ADMIN_ALERT; until then,
                // log an ERROR so SUPERADMIN + FINANCE see it in the service log.
                log.error("Refund webhook refund.processed amount {} != refund.amount_kobo {} on refund {} (paystack_refund_id={}) - leaving status unchanged, needs SUPERADMIN+FINANCE alert",
                        webhookAmount, refund.getAmountKobo(), refund.getId(), paystackRefundId);
                return;
            }
            refundService.markRefunded(refund.getId());
            log.info("Refund {} marked REFUNDED via Paystack webhook", refund.getId());
        } else {
            String msg = optString(data, "message", "refund.failed");
            refundService.markFailed(refund.getId(), "PAYSTACK_REFUND_FAILED", msg);
            log.warn("Refund {} marked FAILED via Paystack webhook: {}", refund.getId(), msg);
        }
    }

    /**
     * Find the refund row behind a refund webhook. First looks up by Paystack's refund id
     * (the fast path once we've stored it). Falls back to {@code data.transaction_reference}
     * → payment attempt → refund, which catches the case where we posted the refund but
     * crashed before persisting the id, so Paystack's retry would otherwise look orphaned.
     * On a successful fallback we attach the id now (PENDING → PROCESSING, adopted=true);
     * if the row already holds a different id, that's a conflict we don't apply.
     */
    private Refund resolveRefundForWebhook(String event, String paystackRefundId, String txnRef) {
        Refund refund = refunds.findByPaystackRefundId(paystackRefundId).orElse(null);
        if (refund != null) return refund;
        if (txnRef == null) return null;

        PaymentAttempt attempt = attempts.findByReference(txnRef).orElse(null);
        if (attempt == null) return null;
        refund = refunds.findByPaymentAttemptId(attempt.getId()).orElse(null);
        if (refund == null) return null;

        if (refund.getPaystackRefundId() != null
                && !paystackRefundId.equals(refund.getPaystackRefundId())) {
            log.warn("Refund webhook {} id={} doesn't match stored id={} on refund {} - dropping",
                    event, paystackRefundId, refund.getPaystackRefundId(), refund.getId());
            return null;
        }
        if (refund.getStatus() == com.mealmove.payment.model.RefundStatus.REFUND_PENDING) {
            log.info("Refund webhook {}: attaching Paystack id={} to pending refund {} via tx_ref fallback",
                    event, paystackRefundId, refund.getId());
            refund = refundService.markProcessing(refund.getId(), paystackRefundId, true);
        }
        return refund;
    }

    /** The status endpoint's handler: EARLY_REVERIFY semantics (success-only). */
    public PaymentStatusResponse verifyOnDemand(String reference, UUID callerId) {
        PaymentAttempt attempt = attempts.findByReference(reference)
                .filter(a -> a.getCustomerId().equals(callerId))
                .orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND",
                        "Payment attempt not found or not yours"));
        if (attempt.getStatus() != AttemptStatus.PENDING) {
            return toStatus(attempt);
        }
        PaystackClient.VerifyResponse verify = paystack.verify(reference);
        self.applyVerificationResult(reference, verify, ApplyMode.EARLY_REVERIFY);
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
        applyInternal(reference, verify, ApplyMode.WEBHOOK);
    }

    /** Scheduler + status-endpoint path: no dedupe row (no Paystack event to dedupe). */
    @Transactional
    public void applyVerificationResult(String reference, PaystackClient.VerifyResponse verify, ApplyMode mode) {
        applyInternal(reference, verify, mode);
    }

    private void applyInternal(String reference, PaystackClient.VerifyResponse verify, ApplyMode mode) {
        PaymentAttempt attempt = attempts.findByReference(reference).orElse(null);
        if (attempt == null) {
            log.warn("Verification for unknown reference {} - ignoring", reference);
            return;
        }

        Instant now = clock.instant();
        attempt.setLastVerifiedAt(now);

        // Already-terminal success states are replay-safe no-ops.
        if (attempt.getStatus() == AttemptStatus.SUCCESS
                || attempt.getStatus() == AttemptStatus.PAID_NEEDS_REFUND) {
            attempts.save(attempt);
            log.info("Attempt {} is already {}; replay no-op", reference, attempt.getStatus());
            return;
        }

        PaystackStatus pstatus = PaystackStatus.of(verify.status());

        if (pstatus == PaystackStatus.SUCCESS) {
            applySuccessOrMismatch(attempt, verify, now);
            return;
        }

        // Non-success response arriving on a FAILED/ABANDONED attempt is a no-op (already final).
        if (attempt.getStatus() != AttemptStatus.PENDING) {
            attempts.save(attempt);
            return;
        }

        // PENDING attempt + non-success response. Mode controls what we apply.
        if (mode == ApplyMode.EARLY_REVERIFY) {
            // Phase A: only apply success. Any non-success response leaves the attempt
            // PENDING until the webhook or Phase B finalises.
            attempts.save(attempt);
            return;
        }
        if (mode == ApplyMode.WEBHOOK && pstatus == PaystackStatus.NON_TERMINAL) {
            // A charge.success webhook triggered re-verify, but Paystack still reports
            // not-settled (rare - Paystack-side race). Wait for a later verify.
            attempts.save(attempt);
            return;
        }

        // Phase B (FINAL_REVERIFY), or WEBHOOK + definite non-success. Apply a terminal state.
        if (pstatus == PaystackStatus.NOT_FOUND) {
            // Reference never made it to Paystack: no money moved. ABANDONED, no event.
            attempt.setStatus(AttemptStatus.ABANDONED);
            attempt.setFailureCode("REFERENCE_NOT_FOUND");
            attempt.setFailureMessage("Paystack has no record of this reference");
            attempt.setFinalizedAt(now);
            attempts.save(attempt);
            ledger.onAttemptTerminalNoRecovery(attempt.getId());
            log.info("Attempt {} finalised as ABANDONED (Paystack NOT_FOUND)", reference);
            return;
        }
        if (mode == ApplyMode.FINAL_REVERIFY && pstatus == PaystackStatus.NON_TERMINAL) {
            // Phase B: window has closed; the customer never finished. ABANDONED, no event.
            attempt.setStatus(AttemptStatus.ABANDONED);
            attempt.setFailureCode(safeUpper(verify.status()));
            attempt.setFailureMessage(verify.gateway_response());
            attempt.setFinalizedAt(now);
            attempts.save(attempt);
            ledger.onAttemptTerminalNoRecovery(attempt.getId());
            log.info("Attempt {} finalised as ABANDONED (phase-B, paystack={})",
                    reference, verify.status());
            return;
        }

        // pstatus == FAILED (Paystack's "failed" or "reversed").
        if (mode == ApplyMode.WEBHOOK) {
            // Customer's card was turned down. Publish payment-failed; order-service records
            // payment_status=FAILED and lets the customer retry inside the window.
            attempt.setStatus(AttemptStatus.FAILED);
            attempt.setFailureCode(safeUpper(verify.status()));
            attempt.setFailureMessage(verify.gateway_response());
            attempt.setFinalizedAt(now);
            attempts.save(attempt);
            ledger.onAttemptTerminalNoRecovery(attempt.getId());
            outbox.write("payment-failed", "Order", attempt.getOrderId().toString(),
                    new PaymentFailedEvent(attempt.getOrderId(),
                            verify.gateway_response() == null ? verify.status() : verify.gateway_response(),
                            now));
            log.info("Payment attempt {} failed at Paystack: status={} message={}",
                    reference, verify.status(), verify.gateway_response());
            return;
        }

        // Phase B + FAILED: window has already closed; order-service has cancelled the order;
        // no customer-visible retry is possible. Record ABANDONED, no event.
        attempt.setStatus(AttemptStatus.ABANDONED);
        attempt.setFailureCode(safeUpper(verify.status()));
        attempt.setFailureMessage(verify.gateway_response());
        attempt.setFinalizedAt(now);
        attempts.save(attempt);
        ledger.onAttemptTerminalNoRecovery(attempt.getId());
        log.info("Attempt {} finalised as ABANDONED (phase-B, paystack={})", reference, verify.status());
    }

    /**
     * Handles any apply path where Paystack reports success. Amount+currency re-check runs
     * first; a mismatch locks the attempt into a FAILED/PAID_NEEDS_REFUND state and NEVER
     * becomes SUCCESS. The pre-check for a sibling SUCCESS runs next so the partial unique
     * index doesn't need to fire on the normal double-charge path.
     */
    private void applySuccessOrMismatch(PaymentAttempt attempt, PaystackClient.VerifyResponse verify, Instant now) {
        boolean amountMatches = verify.amount() == attempt.getAmountKobo();
        boolean currencyMatches = "NGN".equalsIgnoreCase(verify.currency());

        if (verify.fees() != null) attempt.setPaystackFeeKobo(verify.fees());

        if (!amountMatches || !currencyMatches) {
            // VERIFICATION_MISMATCH applies on every success path. Paystack took money, we
            // can't accept it as is. Mark FAILED + needs_refund; no event; Part 3 refunds.
            attempt.setStatus(AttemptStatus.FAILED);
            attempt.setFailureCode("VERIFICATION_MISMATCH");
            attempt.setFailureMessage(String.format(
                    "Paystack verify returned success with amount=%d currency=%s (expected %d NGN)",
                    verify.amount(), verify.currency(), attempt.getAmountKobo()));
            attempt.setNeedsRefund(true);
            attempt.setFinalizedAt(now);
            attempts.save(attempt);
            // The money came in at the wrong amount and will be refunded. Release the
            // reservations so future orders can recover this debt instead.
            ledger.onAttemptTerminalNoRecovery(attempt.getId());
            log.warn("Verification mismatch on reference {}: expected={} kobo NGN, got={} kobo {}; needs_refund=true",
                    attempt.getReference(), attempt.getAmountKobo(), verify.amount(), verify.currency());
            return;
        }

        // Pre-check: is another attempt for this order already SUCCESS?
        if (attempts.existsOtherSuccessForOrder(attempt.getOrderId(), attempt.getId())) {
            recordPaidNeedsRefundInSameTx(attempt, now,
                    "DOUBLE_CHARGE",
                    "Another attempt for this order already succeeded");
            // PAID_NEEDS_REFUND counts as success for the ledger: money came in, even if it
            // will be refunded. The refund will reverse through the normal path.
            ledger.onAttemptSucceeded(attempt.getId());
            log.warn("Double-charge on reference {} (pre-check); recorded PAID_NEEDS_REFUND", attempt.getReference());
            return;
        }

        // Normal success path. If the partial unique index fires here, it's a race: handle
        // via REQUIRES_NEW (user rule: don't catch the violation inside the aborted tx).
        attempt.setStatus(AttemptStatus.SUCCESS);
        attempt.setFailureCode(null);
        attempt.setFailureMessage(null);
        attempt.setFinalizedAt(now);
        try {
            attempts.saveAndFlush(attempt);
        } catch (DataIntegrityViolationException raced) {
            // The outer tx is now poisoned; record the attempt in a new tx and mark this
            // one rollback-only. Paystack won't see a 5xx (the controller got its 200
            // from applyVerifiedWebhook's dedupe row... wait no - rollback discards the
            // dedupe row too, so Paystack retries, and the retry's pre-check hits the
            // committed winning SUCCESS). Both the REQUIRES_NEW and the retry record the
            // same PAID_NEEDS_REFUND state - idempotent.
            self.recordPaidNeedsRefundNewTx(attempt.getId(), verify.fees(), now,
                    "DOUBLE_CHARGE_RACE",
                    "Lost race to unique success index");
            markCurrentTxRollbackOnly();
            log.warn("Double-charge race on reference {}; recorded PAID_NEEDS_REFUND in a new tx",
                    attempt.getReference());
            return;
        }
        ledger.onAttemptSucceeded(attempt.getId());
        BigDecimal naira = BigDecimal.valueOf(attempt.getAmountKobo())
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.UNNECESSARY);
        outbox.write("payment-succeeded", "Order", attempt.getOrderId().toString(),
                new PaymentSucceededEvent(attempt.getOrderId(), attempt.getReference(),
                        naira, now));
        log.info("Payment verified on reference {} (order {})",
                attempt.getReference(), attempt.getOrderId());
    }

    /** Mark this attempt as PAID_NEEDS_REFUND inside the current tx (no index risk). */
    private void recordPaidNeedsRefundInSameTx(PaymentAttempt attempt, Instant now,
                                               String failureCode, String failureMessage) {
        attempt.setStatus(AttemptStatus.PAID_NEEDS_REFUND);
        attempt.setFailureCode(failureCode);
        attempt.setFailureMessage(failureMessage);
        attempt.setNeedsRefund(true);
        attempt.setFinalizedAt(now);
        attempts.save(attempt);
    }

    /** Race fallback: write PAID_NEEDS_REFUND in a fresh tx so the aborted parent can rollback. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPaidNeedsRefundNewTx(UUID attemptId, Long feeKobo, Instant now,
                                           String failureCode, String failureMessage) {
        PaymentAttempt attempt = attempts.findById(attemptId).orElseThrow();
        // Idempotent: a retry path may call this twice.
        if (attempt.getStatus() == AttemptStatus.PAID_NEEDS_REFUND) return;
        attempt.setStatus(AttemptStatus.PAID_NEEDS_REFUND);
        attempt.setFailureCode(failureCode);
        attempt.setFailureMessage(failureMessage);
        attempt.setNeedsRefund(true);
        if (feeKobo != null) attempt.setPaystackFeeKobo(feeKobo);
        attempt.setFinalizedAt(now);
        attempt.setLastVerifiedAt(now);
        attempts.save(attempt);
        // Same ledger rule as the in-tx path: PAID_NEEDS_REFUND is a recovery event. The
        // refund that follows reverses it.
        ledger.onAttemptSucceeded(attemptId);
    }

    /**
     * Marks the current transaction rollback-only when invoked from a Spring-managed tx.
     * Unit tests run without an active transaction; the check keeps them working without
     * needing a Spring context.
     */
    private static void markCurrentTxRollbackOnly() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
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

    private static long optLong(JsonNode node, String field, long fallback) {
        JsonNode value = node == null ? null : node.get(field);
        return (value == null || value.isNull()) ? fallback : value.asLong();
    }

    private static String safeUpper(String s) {
        return s == null ? "UNKNOWN" : s.toUpperCase();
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
