package com.mealmove.gateway.fallback;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * Served when the auth-service circuit breaker is open or a call times out, so callers get a
 * clear 503 instead of a raw connection-refused/timeout error.
 */
@RestController
public class FallbackController {

    @RequestMapping("/fallback/auth-service")
    public ResponseEntity<Map<String, Object>> authServiceUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "timestamp", Instant.now().toString(),
                "status", 503,
                "code", "AUTH_SERVICE_UNAVAILABLE",
                "message", "The authentication service is temporarily unavailable. Please try again shortly."
        ));
    }

    @RequestMapping("/fallback/vendor-service")
    public ResponseEntity<Map<String, Object>> vendorServiceUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "timestamp", Instant.now().toString(),
                "status", 503,
                "code", "VENDOR_SERVICE_UNAVAILABLE",
                "message", "The vendor service is temporarily unavailable. Please try again shortly."
        ));
    }

    @RequestMapping("/fallback/order-service")
    public ResponseEntity<Map<String, Object>> orderServiceUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "timestamp", Instant.now().toString(), "status", 503,
                "code", "ORDER_SERVICE_UNAVAILABLE",
                "message", "The order service is temporarily unavailable. Please try again shortly."
        ));
    }
}
