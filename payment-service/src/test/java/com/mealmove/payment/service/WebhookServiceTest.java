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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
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

    private final ObjectMapper om = JsonMapper.builder().build();
    private final PaystackProperties paystackProperties = new PaystackProperties(
            "http://ignored", SECRET, Duration.ofSeconds(2), Duration.ofSeconds(6));
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);

    private WebhookService service;

    @BeforeEach
    void setUp() {
        service = new WebhookService(paystack, attempts, processedWebhooks, outbox,
                paystackProperties, om, clock);
        // Spring's @Lazy self-proxy isn't built by the plain constructor; wire it to
        // this instance so the self.applyVerifiedWebhook(...) call fires in tests.
        ReflectionTestUtils.setField(service, "self", service);
    }

    // --- HMAC accept/reject ---

    @Test
    void webhook_rejects_wrong_signature_as_401_INVALID_SIGNATURE() {
        byte[] body = "{\"event\":\"charge.success\",\"data\":{\"id\":1,\"reference\":\"MM-x-1\",\"status\":\"success\",\"amount\":500000,\"currency\":\"NGN\"}}"
                .getBytes(StandardCharsets.UTF_8);
        String wrongSig = "0".repeat(128);

        ApiException ex = assertThrows(ApiException.class, () -> service.handleWebhook(body, wrongSig));
        assertEquals("INVALID_SIGNATURE", ex.getCode());
        verifyNoInteractions(attempts, processedWebhooks, outbox, paystack);
    }

    @Test
    void webhook_rejects_missing_signature_as_401_INVALID_SIGNATURE() {
        byte[] body = "{\"event\":\"charge.success\",\"data\":{\"id\":1,\"reference\":\"MM-x-1\"}}"
                .getBytes(StandardCharsets.UTF_8);
        ApiException ex = assertThrows(ApiException.class, () -> service.handleWebhook(body, null));
        assertEquals("INVALID_SIGNATURE", ex.getCode());
        verifyNoInteractions(paystack);
    }

    @Test
    void webhook_accepts_valid_signature_and_calls_paystack_verify() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference);
        String goodSig = sign(body);

        PaymentAttempt attempt = pendingAttempt(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(java.util.Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(new PaystackClient.VerifyResponse(
                55L, "success", reference, 500_000L, "NGN", 7_600L, "Approved", "2026-12-23T10:00:00Z"));

        service.handleWebhook(body, goodSig);

        verify(paystack).verify(reference);
        verify(processedWebhooks).save(any(ProcessedWebhook.class));
        verify(outbox).write(eq("payment-succeeded"), eq("Order"), eq(orderId.toString()),
                any(PaymentSucceededEvent.class));
    }

    // --- mismatch -> FAILED + NEEDS_REFUND, no event ---

    @Test
    void verification_amount_mismatch_marks_FAILED_needsRefund_and_does_not_publish() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference);
        String goodSig = sign(body);

        PaymentAttempt attempt = pendingAttempt(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(java.util.Optional.of(attempt));
        // Paystack says success but with the wrong amount (off-by-one kobo).
        when(paystack.verify(reference)).thenReturn(new PaystackClient.VerifyResponse(
                55L, "success", reference, 499_999L, "NGN", 7_600L, "Approved", "2026-12-23T10:00:00Z"));

        service.handleWebhook(body, goodSig);

        ArgumentCaptor<PaymentAttempt> saved = ArgumentCaptor.forClass(PaymentAttempt.class);
        verify(attempts).save(saved.capture());
        PaymentAttempt after = saved.getValue();
        assertEquals(AttemptStatus.FAILED, after.getStatus());
        assertEquals("VERIFICATION_MISMATCH", after.getFailureCode());
        assertTrue(after.isNeedsRefund(), "amount mismatch with paystack=success must set needsRefund=true");
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void verification_currency_mismatch_also_marks_NEEDS_REFUND() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference);
        String goodSig = sign(body);

        PaymentAttempt attempt = pendingAttempt(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(java.util.Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(new PaystackClient.VerifyResponse(
                55L, "success", reference, 500_000L, "GHS", 7_600L, "Approved", null));

        service.handleWebhook(body, goodSig);

        ArgumentCaptor<PaymentAttempt> saved = ArgumentCaptor.forClass(PaymentAttempt.class);
        verify(attempts).save(saved.capture());
        assertEquals(AttemptStatus.FAILED, saved.getValue().getStatus());
        assertEquals("VERIFICATION_MISMATCH", saved.getValue().getFailureCode());
        assertTrue(saved.getValue().isNeedsRefund());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void verification_failed_status_publishes_payment_failed_without_needsRefund() {
        UUID orderId = UUID.randomUUID();
        String reference = "MM-" + orderId + "-1";
        byte[] body = asBody("charge.success", 55, reference);
        String goodSig = sign(body);

        PaymentAttempt attempt = pendingAttempt(reference, orderId, 500_000L);
        when(attempts.findByReference(reference)).thenReturn(java.util.Optional.of(attempt));
        when(paystack.verify(reference)).thenReturn(new PaystackClient.VerifyResponse(
                55L, "failed", reference, 500_000L, "NGN", null, "Card declined", null));

        service.handleWebhook(body, goodSig);

        verify(outbox).write(eq("payment-failed"), eq("Order"), eq(orderId.toString()),
                any(PaymentFailedEvent.class));
        ArgumentCaptor<PaymentAttempt> saved = ArgumentCaptor.forClass(PaymentAttempt.class);
        verify(attempts).save(saved.capture());
        assertFalse(saved.getValue().isNeedsRefund());
    }

    // --- dedupe key, including the reference fallback ---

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

    // --- helpers ---

    private byte[] asBody(String event, long paystackId, String reference) {
        return ("{\"event\":\"" + event + "\",\"data\":{\"id\":" + paystackId
                + ",\"reference\":\"" + reference + "\",\"status\":\"success\",\"amount\":500000,\"currency\":\"NGN\"}}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static PaymentAttempt pendingAttempt(String reference, UUID orderId, long amountKobo) {
        return PaymentAttempt.builder()
                .id(UUID.randomUUID())
                .orderId(orderId)
                .customerId(UUID.randomUUID())
                .attemptNo(1)
                .reference(reference)
                .amountKobo(amountKobo)
                .currency("NGN")
                .status(AttemptStatus.PENDING)
                .initializedAt(Instant.parse("2026-12-23T09:59:00Z"))
                .build();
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
