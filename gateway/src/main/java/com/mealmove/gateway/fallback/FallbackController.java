package com.mealmove.gateway.fallback;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Served when the auth-service circuit breaker is open or a call times out, so callers get a
 * clear 503 instead of a raw connection-refused/timeout error.
 *
 * <p>The fallback response is built inside the gateway (no proxy hop) and must carry the
 * same {@code X-Trace-Id} header + {@code traceId} body field a proxied response would, so
 * users and support can match a 503 screenshot to the gateway's log for that request.
 */
@RestController
public class FallbackController {

    private final Tracer tracer;

    public FallbackController(Tracer tracer) { this.tracer = tracer; }

    @RequestMapping("/fallback/auth-service")
    public ResponseEntity<Map<String, Object>> authServiceUnavailable() {
        return build("AUTH_SERVICE_UNAVAILABLE",
                "The authentication service is temporarily unavailable. Please try again shortly.");
    }

    @RequestMapping("/fallback/vendor-service")
    public ResponseEntity<Map<String, Object>> vendorServiceUnavailable() {
        return build("VENDOR_SERVICE_UNAVAILABLE",
                "The vendor service is temporarily unavailable. Please try again shortly.");
    }

    @RequestMapping("/fallback/order-service")
    public ResponseEntity<Map<String, Object>> orderServiceUnavailable() {
        return build("ORDER_SERVICE_UNAVAILABLE",
                "The order service is temporarily unavailable. Please try again shortly.");
    }

    @RequestMapping("/fallback/notification-service")
    public ResponseEntity<Map<String, Object>> notificationServiceUnavailable() {
        return build("NOTIFICATION_SERVICE_UNAVAILABLE",
                "The notification service is temporarily unavailable. Please try again shortly.");
    }

    @RequestMapping("/fallback/payment-service")
    public ResponseEntity<Map<String, Object>> paymentServiceUnavailable() {
        return build("PAYMENT_SERVICE_UNAVAILABLE",
                "The payment service is temporarily unavailable. Please try again shortly.");
    }

    /** Dedicated fallback for the Paystack webhook so retries hit this breaker in isolation. */
    @RequestMapping("/fallback/payment-webhook")
    public ResponseEntity<Map<String, Object>> paymentWebhookUnavailable() {
        return build("PAYMENT_WEBHOOK_UNAVAILABLE",
                "The payment webhook endpoint is temporarily unavailable. Please try again shortly.");
    }

    private ResponseEntity<Map<String, Object>> build(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", 503);
        body.put("code", code);
        body.put("message", message);
        String traceId = currentTraceId();
        ResponseEntity.BodyBuilder entity = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE);
        if (traceId != null) {
            body.put("traceId", traceId);
            entity.header("X-Trace-Id", traceId);
        }
        return entity.body(body);
    }

    private String currentTraceId() {
        Span span = tracer.currentSpan();
        return span == null ? null : span.context().traceId();
    }
}
