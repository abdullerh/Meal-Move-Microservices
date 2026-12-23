package com.mealmove.payment.localtest;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stand-in for Paystack. Only registered under the {@code paystack-local} profile; without
 * the profile the fake endpoints 404 and the real Paystack is used. The real {@link
 * com.mealmove.payment.service.PaystackClient} points at this controller via
 * {@code application-paystack-local.yml}.
 *
 * <p>The tests drive this fake by programming its canned responses through
 * {@code POST /paystack-fake/__program/verify/{reference}}, so individual verification cases
 * can set success, wrong-amount, wrong-currency, or failed payloads at will.
 */
@Slf4j
@Profile("paystack-local")
@RestController
@RequestMapping("/paystack-fake")
public class PaystackFakeController {

    /** Keyed by reference. Default: a plausible success response that matches the attempt's amount. */
    private final Map<String, Map<String, Object>> programmedVerify = new ConcurrentHashMap<>();
    /** Keyed by the next-expected initialize reference -> the response to return. */
    private final Map<String, Map<String, Object>> programmedInitialize = new ConcurrentHashMap<>();
    /** Default: succeed with a plausible access_code/authorization_url. */
    private volatile boolean initializeShouldFail = false;

    @PostMapping("/transaction/initialize")
    public ResponseEntity<Map<String, Object>> initialize(@RequestBody Map<String, Object> body) {
        if (initializeShouldFail) {
            return ResponseEntity.status(503).body(Map.of(
                    "status", false, "message", "Programmed failure"));
        }
        String reference = String.valueOf(body.get("reference"));
        Map<String, Object> programmed = programmedInitialize.remove(reference);
        if (programmed != null) return ResponseEntity.ok(programmed);
        return ResponseEntity.ok(Map.of(
                "status", true,
                "message", "Authorization URL created",
                "data", Map.of(
                        "authorization_url", "http://localhost:8084/paystack-fake/checkout/" + reference,
                        "access_code", "AC_" + reference,
                        "reference", reference)));
    }

    @GetMapping("/transaction/verify/{reference}")
    public ResponseEntity<Map<String, Object>> verify(@PathVariable String reference) {
        Map<String, Object> programmed = programmedVerify.get(reference);
        if (programmed != null) return ResponseEntity.ok(programmed);
        // Default: say "pending" so the verification case doesn't accidentally succeed when
        // the test forgot to program a response. The caller sees the attempt stay PENDING.
        return ResponseEntity.ok(Map.of(
                "status", true,
                "message", "Verification retrieved",
                "data", Map.of(
                        "id", System.currentTimeMillis(),
                        "status", "abandoned",
                        "reference", reference,
                        "amount", 0,
                        "currency", "NGN",
                        "gateway_response", "No programmed response")));
    }

    // --- test-only control endpoints ---

    @PostMapping("/__program/verify/{reference}")
    public ResponseEntity<Void> programVerify(@PathVariable String reference,
                                              @RequestBody Map<String, Object> dataNode) {
        programmedVerify.put(reference, Map.of(
                "status", true,
                "message", "Verification retrieved",
                "data", dataNode));
        log.info("Fake Paystack: programmed verify({}) with keys {}", reference, dataNode.keySet());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/__program/initialize-fail")
    public ResponseEntity<Void> programInitializeFail(@RequestParam boolean fail) {
        this.initializeShouldFail = fail;
        return ResponseEntity.ok().build();
    }

    @PostMapping("/__program/reset")
    public ResponseEntity<Void> reset() {
        programmedVerify.clear();
        programmedInitialize.clear();
        initializeShouldFail = false;
        return ResponseEntity.ok().build();
    }
}
