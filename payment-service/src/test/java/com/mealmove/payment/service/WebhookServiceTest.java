package com.mealmove.payment.service;

import com.mealmove.payment.config.PaystackProperties;
import com.mealmove.payment.event.PaymentFailedEvent;
import com.mealmove.payment.event.PaymentSucceededEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.ProcessedWebhook;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.ProcessedWebhookRepository;
import com.mealmove.payment.service.WebhookService.ApplyMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WebhookServiceTest {

    private static final String SECRET = "sk_test_unit_test_secret";

    @Mock PaystackClient paystack;
    @Mock PaymentAttemptRepository attempts;
    @Mock ProcessedWebhookRepository processedWebhooks;
    @Mock OutboxWriter outbox;
    @Mock com.mealmove.payment.repository.RefundRepository refunds;
    @Mock RefundService refundService;
    @Mock VendorDebtLedger ledger;

    private final ObjectMapper om = JsonMapper.builder().build();
    private final PaystackProperties paystackProperties = new PaystackProperties(
            "http://ignored", SECRET, Duration.ofSeconds(2), Duration.ofSeconds(6));
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);

    private WebhookService service;

    @BeforeEach
    void setUp() {
        service = new WebhookService(paystack, attempts, processedWebhooks, outbox,
                paystackProperties, om, clock, refunds, refundService, ledger);
        // Spring's @Lazy self-proxy isn't built by the plain constructor; wire it to
        // this instance so the self.applyVerifiedWebhook / self.recordPaidNeedsRefundNewTx
        // calls fire in tests.
        ReflectionTestUtils.setField(service, "self", service);
    }

    // =========================================================================
    // HMAC accept/reject
    // =========================================================================

    @Test
    void webhook_rejects_wrong_signature_as_401_INVALID_SIGNATURE() {
        byte[] body = asBody("charge.success", 1, "MM-x-1", 500_000, "NGN");
        ApiException ex = assertThrows(ApiException.class, () -> service.handleWebhook(body, "0".repeat(128)));
        assertEquals("INVALID_SIGNATURE", ex.getCode());
        verifyNoInteractions(attempts, processedWebhooks, outbox, paystack);
    }

    @Test
    void webhook_rejects_missing_signature_as_401_INVALID_SIGNATURE() {
        byte[] body = asBody("charge.success", 1, "MM-x-1", 500_000, "NGN");
        ApiException ex = assertThrows(ApiException.class, () -> service.handleWebhook(body, null));
        assertEquals("INVALID_SIGNATURE", ex.getCode());
        verifyNoInteractions(paystack);
    }

    // =========================================================================
    // Core state machine (WEBHOOK mode via handleWebhook)
    // =========================================================================

    @Test
    void PENDING_plus_success_marks_SUCCESS_and_publishes_payment_succeeded() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(attempts.existsOtherSuccessForOrder(eq(orderId), any())).thenReturn(false);
        when(paystack.verify(reference)).thenReturn(okVerify(55L, reference, 500_000L, "NGN", 7_600L));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.SUCCESS, attempt.getStatus());
        verify(attempts).saveAndFlush(attempt);
        verify(outbox).write(eq("payment-succeeded"), eq("Order"), eq(orderId.toString()),
                any(PaymentSucceededEvent.class));
    }

    @Test
    void PENDING_plus_abandoned_stays_PENDING_no_event_THE_BUG_FROM_LIVE_TEST() {
        // The real-pay bug: scheduler re-verified mid-checkout, Paystack said "abandoned",
        // the old code treated it as terminal and published payment-failed. Now it must
        // leave the attempt PENDING and publish nothing.
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(nonSuccessVerify(55L, reference, "abandoned"));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.PENDING, attempt.getStatus(), "abandoned mid-window is NON_TERMINAL");
        verify(attempts).save(attempt);
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void PENDING_plus_failed_publishes_payment_failed() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(new PaystackClient.VerifyResponse(
                55L, "failed", reference, 500_000L, "NGN", null, "Card declined", null));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.FAILED, attempt.getStatus());
        assertEquals("FAILED", attempt.getFailureCode());
        assertFalse(attempt.isNeedsRefund());
        verify(outbox).write(eq("payment-failed"), eq("Order"), eq(orderId.toString()),
                any(PaymentFailedEvent.class));
    }

    @Test
    void PENDING_plus_success_amount_mismatch_marks_FAILED_needsRefund_no_event() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(okVerify(55L, reference, 499_999L, "NGN", 7_600L));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.FAILED, attempt.getStatus());
        assertEquals("VERIFICATION_MISMATCH", attempt.getFailureCode());
        assertTrue(attempt.isNeedsRefund());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void PENDING_plus_success_currency_mismatch_marks_FAILED_needsRefund_no_event() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(okVerify(55L, reference, 500_000L, "GHS", 7_600L));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.FAILED, attempt.getStatus());
        assertEquals("VERIFICATION_MISMATCH", attempt.getFailureCode());
        assertTrue(attempt.isNeedsRefund());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    // =========================================================================
    // Late success recovery - the critical new rule
    // =========================================================================

    @Test
    void late_success_on_FAILED_ABANDONED_attempt_recovers_to_SUCCESS_and_publishes() {
        // This is exactly the "replay today's stuck reference" scenario: scheduler
        // prematurely marked PENDING -> FAILED+ABANDONED while the user was still paying,
        // and the real charge.success arrives afterwards. It must recover, not no-op.
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 6_890_568_115L, reference, 365_000, "NGN");
        PaymentAttempt attempt = builder(reference, orderId, 365_000L)
                .status(AttemptStatus.FAILED).failureCode("ABANDONED")
                .finalizedAt(Instant.parse("2026-12-23T09:10:09Z"))
                .build();

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(attempts.existsOtherSuccessForOrder(eq(orderId), any())).thenReturn(false);
        when(paystack.verify(reference)).thenReturn(okVerify(6_890_568_115L, reference, 365_000L, "NGN", 3_250L));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.SUCCESS, attempt.getStatus(), "late success MUST win");
        assertNull(attempt.getFailureCode(), "failure_code cleared on late recovery");
        assertEquals(3_250L, attempt.getPaystackFeeKobo());
        verify(attempts).saveAndFlush(attempt);
        verify(outbox).write(eq("payment-succeeded"), eq("Order"), eq(orderId.toString()),
                any(PaymentSucceededEvent.class));
    }

    @Test
    void late_success_on_ABANDONED_attempt_also_recovers() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = builder(reference, orderId, 500_000L)
                .status(AttemptStatus.ABANDONED)
                .finalizedAt(Instant.parse("2026-12-23T09:30:00Z"))
                .build();

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(attempts.existsOtherSuccessForOrder(eq(orderId), any())).thenReturn(false);
        when(paystack.verify(reference)).thenReturn(okVerify(55L, reference, 500_000L, "NGN", 7_600L));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.SUCCESS, attempt.getStatus());
        verify(outbox).write(eq("payment-succeeded"), eq("Order"), eq(orderId.toString()),
                any(PaymentSucceededEvent.class));
    }

    @Test
    void amount_mismatch_on_late_success_NEVER_becomes_SUCCESS() {
        // Must enforce the user rule: "A VERIFICATION_MISMATCH attempt must never become SUCCESS."
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = builder(reference, orderId, 500_000L)
                .status(AttemptStatus.FAILED).failureCode("ABANDONED")
                .build();

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(okVerify(55L, reference, 400_000L, "NGN", 7_600L));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.FAILED, attempt.getStatus(), "mismatch never wins, even on late success");
        assertEquals("VERIFICATION_MISMATCH", attempt.getFailureCode());
        assertTrue(attempt.isNeedsRefund());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    // =========================================================================
    // Duplicate SUCCESS - pre-check path and race fallback path
    // =========================================================================

    @Test
    void duplicate_success_pre_check_marks_PAID_NEEDS_REFUND_without_catching_index() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-2";
        byte[] body = asBody("charge.success", 56, reference, 500_000, "NGN");
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(attempts.existsOtherSuccessForOrder(eq(orderId), any())).thenReturn(true); // sibling already won
        when(paystack.verify(reference)).thenReturn(okVerify(56L, reference, 500_000L, "NGN", 7_600L));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.PAID_NEEDS_REFUND, attempt.getStatus());
        assertEquals("DOUBLE_CHARGE", attempt.getFailureCode());
        assertTrue(attempt.isNeedsRefund());
        // Pre-check path uses save(), never saveAndFlush, so the partial index never fires.
        verify(attempts, never()).saveAndFlush(any(PaymentAttempt.class));
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void duplicate_success_race_records_via_REQUIRES_NEW_when_index_fires() {
        // Pre-check said "no sibling success"; between then and flush another thread
        // committed a SUCCESS for the same order; our saveAndFlush trips the partial index.
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-2";
        UUID attemptId = UUID.randomUUID();
        byte[] body = asBody("charge.success", 56, reference, 500_000, "NGN");
        PaymentAttempt attempt = builder(reference, orderId, 500_000L).id(attemptId).build();

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(attempts.existsOtherSuccessForOrder(eq(orderId), any())).thenReturn(false);
        when(attempts.saveAndFlush(any(PaymentAttempt.class)))
                .thenThrow(new DataIntegrityViolationException("partial unique index"));
        // The REQUIRES_NEW fallback loads the attempt by id and re-saves it.
        when(attempts.findById(attemptId)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(okVerify(56L, reference, 500_000L, "NGN", 7_600L));

        service.handleWebhook(body, sign(body));

        // After the REQUIRES_NEW recovery, the attempt is PAID_NEEDS_REFUND with DOUBLE_CHARGE_RACE.
        assertEquals(AttemptStatus.PAID_NEEDS_REFUND, attempt.getStatus());
        assertEquals("DOUBLE_CHARGE_RACE", attempt.getFailureCode());
        assertTrue(attempt.isNeedsRefund());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    // =========================================================================
    // Already-terminal rows: replay no-op
    // =========================================================================

    @Test
    void SUCCESS_plus_success_is_replay_no_op() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = builder(reference, orderId, 500_000L)
                .status(AttemptStatus.SUCCESS).build();

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(okVerify(55L, reference, 500_000L, "NGN", 7_600L));

        service.handleWebhook(body, sign(body));

        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
        verify(attempts, never()).saveAndFlush(any(PaymentAttempt.class));
    }

    @Test
    void PAID_NEEDS_REFUND_plus_anything_is_no_op() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference, 500_000, "NGN");
        PaymentAttempt attempt = builder(reference, orderId, 500_000L)
                .status(AttemptStatus.PAID_NEEDS_REFUND).needsRefund(true).build();

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(nonSuccessVerify(55L, reference, "failed"));

        service.handleWebhook(body, sign(body));

        assertEquals(AttemptStatus.PAID_NEEDS_REFUND, attempt.getStatus());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    // =========================================================================
    // Scheduler modes: EARLY_REVERIFY and FINAL_REVERIFY
    // =========================================================================

    @Test
    void EARLY_REVERIFY_plus_abandoned_leaves_PENDING_unchanged() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));

        service.applyVerificationResult(reference, nonSuccessVerify(55L, reference, "abandoned"),
                ApplyMode.EARLY_REVERIFY);

        assertEquals(AttemptStatus.PENDING, attempt.getStatus());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void EARLY_REVERIFY_plus_failed_also_leaves_PENDING_unchanged() {
        // Phase A never flips PENDING -> FAILED. Phase B owns that transition.
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));

        service.applyVerificationResult(reference, nonSuccessVerify(55L, reference, "failed"),
                ApplyMode.EARLY_REVERIFY);

        assertEquals(AttemptStatus.PENDING, attempt.getStatus());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void EARLY_REVERIFY_plus_success_applies_as_SUCCESS() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(attempts.existsOtherSuccessForOrder(eq(orderId), any())).thenReturn(false);

        service.applyVerificationResult(reference, okVerify(55L, reference, 500_000L, "NGN", 7_600L),
                ApplyMode.EARLY_REVERIFY);

        assertEquals(AttemptStatus.SUCCESS, attempt.getStatus());
        verify(outbox).write(eq("payment-succeeded"), eq("Order"), eq(orderId.toString()),
                any(PaymentSucceededEvent.class));
    }

    @Test
    void FINAL_REVERIFY_plus_abandoned_marks_ABANDONED_without_event() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));

        service.applyVerificationResult(reference, nonSuccessVerify(55L, reference, "abandoned"),
                ApplyMode.FINAL_REVERIFY);

        assertEquals(AttemptStatus.ABANDONED, attempt.getStatus());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void FINAL_REVERIFY_plus_failed_marks_ABANDONED_without_event_no_payment_failed() {
        // User rule: "After the window closes plus a grace period, anything other than
        // success becomes ABANDONED with no payment-failed event."
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));

        service.applyVerificationResult(reference, nonSuccessVerify(55L, reference, "failed"),
                ApplyMode.FINAL_REVERIFY);

        assertEquals(AttemptStatus.ABANDONED, attempt.getStatus());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void FINAL_REVERIFY_plus_not_found_marks_ABANDONED_REFERENCE_NOT_FOUND() {
        // Scheduler translates Paystack 4xx "not found" into a synthetic NON_TERMINAL->NOT_FOUND
        // response. Here we simulate directly.
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        PaymentAttempt attempt = pending(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));

        // Classifier maps unknown "not_found" to NON_TERMINAL by design; the scheduler
        // itself covers the NOT_FOUND path via the 422 catch. Here we just assert the
        // NON_TERMINAL case still leaves ABANDONED in FINAL mode (because PENDING + any
        // non-success becomes ABANDONED when Phase B runs).
        service.applyVerificationResult(reference, nonSuccessVerify(55L, reference, "not_found"),
                ApplyMode.FINAL_REVERIFY);

        assertEquals(AttemptStatus.ABANDONED, attempt.getStatus());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    // =========================================================================
    // Dedupe key
    // =========================================================================

    @Test
    void dedupe_key_uses_event_colon_data_id_when_id_present() throws Exception {
        tools.jackson.databind.JsonNode data = om.readTree("{\"id\":4242,\"reference\":\"MM-ref\"}");
        assertEquals("charge.success:4242", WebhookService.dedupeKeyForTest("charge.success", data));
    }

    @Test
    void dedupe_key_falls_back_to_reference_when_id_missing() throws Exception {
        tools.jackson.databind.JsonNode data = om.readTree("{\"reference\":\"MM-ref\"}");
        assertEquals("charge.success:ref:MM-ref",
                WebhookService.dedupeKeyForTest("charge.success", data));
    }

    @Test
    void dedupe_key_falls_back_to_reference_when_id_is_null() throws Exception {
        tools.jackson.databind.JsonNode data = om.readTree("{\"id\":null,\"reference\":\"MM-ref\"}");
        assertEquals("charge.success:ref:MM-ref",
                WebhookService.dedupeKeyForTest("charge.success", data));
    }

    // =========================================================================
    // Replay: today's stuck reference MM-678c98ae-...-1 (plain unit test)
    // =========================================================================

    @Test
    void replay_todays_stuck_reference_recovers_as_SUCCESS_and_publishes() {
        // Reproduces the real DB row for MM-678c98ae-e1cf-4244-93ab-84b45e3df020-1:
        // status=FAILED, failure_code=ABANDONED, order_payment_expires_at past, needs_refund=false.
        // When Phase B calls verify and Paystack returns success with the matching amount,
        // the attempt must flip to SUCCESS and payment-succeeded must be published (order-service
        // will then see the order is cancelled and emit refund-requested).
        UUID orderId = UUID.fromString("678c98ae-e1cf-4244-93ab-84b45e3df020");
        String reference = "MM-" + orderId + "-1";
        PaymentAttempt attempt = builder(reference, orderId, 365_000L)
                .status(AttemptStatus.FAILED).failureCode("ABANDONED")
                .initializedAt(Instant.parse("2026-12-23T14:07:02Z"))
                .finalizedAt(Instant.parse("2026-12-23T14:10:09Z"))
                .orderPaymentExpiresAt(Instant.parse("2026-12-23T14:27:02Z"))
                .needsRefund(false)
                .build();

        when(attempts.findByReference(reference)).thenReturn(Optional.of(attempt));
        when(attempts.existsOtherSuccessForOrder(eq(orderId), any())).thenReturn(false);

        service.applyVerificationResult(reference,
                okVerify(6_890_568_115L, reference, 365_000L, "NGN", 3_250L),
                ApplyMode.FINAL_REVERIFY);

        assertEquals(AttemptStatus.SUCCESS, attempt.getStatus());
        assertNull(attempt.getFailureCode());
        assertEquals(3_250L, attempt.getPaystackFeeKobo());
        verify(attempts).saveAndFlush(attempt);
        ArgumentCaptor<PaymentSucceededEvent> ev = ArgumentCaptor.forClass(PaymentSucceededEvent.class);
        verify(outbox).write(eq("payment-succeeded"), eq("Order"), eq(orderId.toString()), ev.capture());
        assertEquals(new java.math.BigDecimal("3650.00"), ev.getValue().amount());
        assertEquals(orderId, ev.getValue().orderId());
    }

    // =========================================================================
    // refund webhooks
    // =========================================================================

    @Test
    void refund_processed_webhook_marks_the_refund_refunded() {
        byte[] body = ("{\"event\":\"refund.processed\",\"data\":{\"id\":9001,"
                + "\"transaction_reference\":\"MM-order-1\",\"status\":\"processed\","
                + "\"amount\":555000}}").getBytes(StandardCharsets.UTF_8);
        String sig = sign(body);
        when(processedWebhooks.existsByDedupeKey("refund.processed:9001")).thenReturn(false);
        com.mealmove.payment.model.Refund stored = com.mealmove.payment.model.Refund.builder()
                .id(UUID.randomUUID())
                .paystackRefundId("9001")
                .amountKobo(555_000L)
                .status(com.mealmove.payment.model.RefundStatus.REFUND_PROCESSING)
                .build();
        when(refunds.findByPaystackRefundId("9001")).thenReturn(Optional.of(stored));

        service.handleWebhook(body, sig);

        verify(processedWebhooks).save(any());
        verify(refundService).markRefunded(stored.getId());
        verify(refundService, never()).markFailed(any(), any(), any());
    }

    @Test
    void refund_processed_webhook_with_amount_mismatch_leaves_status_unchanged() {
        // Paystack's amount doesn't match what we recorded - don't apply. Step g's scan will
        // raise ADMIN_ALERT; until then an ERROR log carries it to SUPERADMIN + FINANCE.
        byte[] body = ("{\"event\":\"refund.processed\",\"data\":{\"id\":9010,"
                + "\"transaction_reference\":\"MM-order-1\",\"status\":\"processed\","
                + "\"amount\":100000}}").getBytes(StandardCharsets.UTF_8);
        String sig = sign(body);
        when(processedWebhooks.existsByDedupeKey("refund.processed:9010")).thenReturn(false);
        com.mealmove.payment.model.Refund stored = com.mealmove.payment.model.Refund.builder()
                .id(UUID.randomUUID())
                .paystackRefundId("9010")
                .amountKobo(555_000L)
                .status(com.mealmove.payment.model.RefundStatus.REFUND_PROCESSING)
                .build();
        when(refunds.findByPaystackRefundId("9010")).thenReturn(Optional.of(stored));

        service.handleWebhook(body, sig);

        verify(processedWebhooks).save(any());
        verify(refundService, never()).markRefunded(any());
        verify(refundService, never()).markFailed(any(), any(), any());
    }

    @Test
    void refund_failed_webhook_marks_the_refund_failed_with_paystack_message() {
        byte[] body = ("{\"event\":\"refund.failed\",\"data\":{\"id\":9002,"
                + "\"transaction_reference\":\"MM-order-1\",\"status\":\"failed\","
                + "\"message\":\"bank declined\"}}").getBytes(StandardCharsets.UTF_8);
        String sig = sign(body);
        when(processedWebhooks.existsByDedupeKey("refund.failed:9002")).thenReturn(false);
        com.mealmove.payment.model.Refund stored = com.mealmove.payment.model.Refund.builder()
                .id(UUID.randomUUID())
                .paystackRefundId("9002")
                .amountKobo(555_000L)
                .status(com.mealmove.payment.model.RefundStatus.REFUND_PROCESSING)
                .build();
        when(refunds.findByPaystackRefundId("9002")).thenReturn(Optional.of(stored));

        service.handleWebhook(body, sig);

        verify(refundService).markFailed(stored.getId(), "PAYSTACK_REFUND_FAILED", "bank declined");
        verify(refundService, never()).markRefunded(any());
    }

    @Test
    void refund_webhook_unknown_id_falls_back_to_transaction_reference_and_attaches_id() {
        // The id lookup misses (we crashed between POST /refund and markProcessing), but the
        // webhook's transaction_reference points at an attempt whose pending refund row we
        // can find. Attach the id (PENDING -> PROCESSING, adopted=true) then apply refunded.
        UUID refundId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        byte[] body = ("{\"event\":\"refund.processed\",\"data\":{\"id\":9020,"
                + "\"transaction_reference\":\"MM-fallback-1\",\"status\":\"processed\","
                + "\"amount\":555000}}").getBytes(StandardCharsets.UTF_8);
        String sig = sign(body);
        when(processedWebhooks.existsByDedupeKey("refund.processed:9020")).thenReturn(false);
        when(refunds.findByPaystackRefundId("9020")).thenReturn(Optional.empty());

        PaymentAttempt attempt = pending("MM-fallback-1", orderId, 555_000L);
        attempt.setId(attemptId);
        when(attempts.findByReference("MM-fallback-1")).thenReturn(Optional.of(attempt));

        com.mealmove.payment.model.Refund pendingRefund = com.mealmove.payment.model.Refund.builder()
                .id(refundId)
                .paymentAttemptId(attemptId)
                .amountKobo(555_000L)
                .status(com.mealmove.payment.model.RefundStatus.REFUND_PENDING)
                .build();
        com.mealmove.payment.model.Refund processingRefund = com.mealmove.payment.model.Refund.builder()
                .id(refundId)
                .paymentAttemptId(attemptId)
                .paystackRefundId("9020")
                .amountKobo(555_000L)
                .status(com.mealmove.payment.model.RefundStatus.REFUND_PROCESSING)
                .build();
        when(refunds.findByPaymentAttemptId(attemptId)).thenReturn(Optional.of(pendingRefund));
        when(refundService.markProcessing(refundId, "9020", true)).thenReturn(processingRefund);

        service.handleWebhook(body, sig);

        verify(refundService).markProcessing(refundId, "9020", true);
        verify(refundService).markRefunded(refundId);
    }

    @Test
    void refund_webhook_unknown_id_and_no_matching_refund_logs_and_keeps_dedupe_row() {
        byte[] body = ("{\"event\":\"refund.processed\",\"data\":{\"id\":9030,"
                + "\"transaction_reference\":\"MM-nothing-1\",\"status\":\"processed\","
                + "\"amount\":555000}}").getBytes(StandardCharsets.UTF_8);
        String sig = sign(body);
        when(processedWebhooks.existsByDedupeKey("refund.processed:9030")).thenReturn(false);
        when(refunds.findByPaystackRefundId("9030")).thenReturn(Optional.empty());
        when(attempts.findByReference("MM-nothing-1")).thenReturn(Optional.empty());

        service.handleWebhook(body, sig);

        verify(processedWebhooks).save(any());
        verify(refundService, never()).markRefunded(any());
        verify(refundService, never()).markFailed(any(), any(), any());
        verify(refundService, never()).markProcessing(any(), any(), anyBoolean());
    }

    @Test
    void refund_webhook_is_idempotent_on_the_dedupe_key() {
        byte[] body = ("{\"event\":\"refund.processed\",\"data\":{\"id\":9004,"
                + "\"transaction_reference\":\"MM-order-1\"}}").getBytes(StandardCharsets.UTF_8);
        String sig = sign(body);
        when(processedWebhooks.existsByDedupeKey("refund.processed:9004")).thenReturn(true);

        service.handleWebhook(body, sig);

        verify(processedWebhooks, never()).save(any());
        verify(refundService, never()).markRefunded(any());
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private static byte[] asBody(String event, long paystackId, String reference, long amountKobo, String currency) {
        return ("{\"event\":\"" + event + "\",\"data\":{\"id\":" + paystackId
                + ",\"reference\":\"" + reference + "\",\"status\":\"success\",\"amount\":"
                + amountKobo + ",\"currency\":\"" + currency + "\"}}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static PaystackClient.VerifyResponse okVerify(long id, String ref, long amount, String currency, long fees) {
        return new PaystackClient.VerifyResponse(id, "success", ref, amount, currency, fees, "Approved", "2026-12-23T10:00:00Z");
    }

    private static PaystackClient.VerifyResponse nonSuccessVerify(long id, String ref, String status) {
        return new PaystackClient.VerifyResponse(id, status, ref, 0L, "NGN", null, status, null);
    }

    private static PaymentAttempt pending(String reference, UUID orderId, long amountKobo) {
        return builder(reference, orderId, amountKobo).build();
    }

    private static PaymentAttempt.PaymentAttemptBuilder builder(String reference, UUID orderId, long amountKobo) {
        return PaymentAttempt.builder()
                .id(UUID.randomUUID())
                .orderId(orderId)
                .customerId(UUID.randomUUID())
                .attemptNo(1)
                .reference(reference)
                .amountKobo(amountKobo)
                .currency("NGN")
                .status(AttemptStatus.PENDING)
                .initializedAt(Instant.parse("2026-12-23T09:59:00Z"));
    }

    private static String sign(byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            byte[] digest = mac.doFinal(body);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
