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

    /** Account-resolve: the name returned for the next /bank/resolve call. */
    private volatile String nextResolveName = "Sadiq Abdullahi Musa";
    /** Subaccounts the fake has created: subaccount_code -> active. */
    private final Map<String, Boolean> subaccounts = new ConcurrentHashMap<>();
    /** Monotonic suffix so each MM-local subaccount code is distinct within a run. */
    private final java.util.concurrent.atomic.AtomicInteger subaccountSeq = new java.util.concurrent.atomic.AtomicInteger();

    /** The body of the most recent /transaction/initialize call, for test assertions. */
    private volatile Map<String, Object> lastInitializeBody;

    @PostMapping("/transaction/initialize")
    public ResponseEntity<Map<String, Object>> initialize(@RequestBody Map<String, Object> body) {
        // Capture the whole payload so tests can read back subaccount/transaction_charge/bearer.
        this.lastInitializeBody = new java.util.LinkedHashMap<>(body);
        log.info("Fake Paystack: /transaction/initialize received subaccount={} transaction_charge={} bearer={} amount={} reference={}",
                body.get("subaccount"), body.get("transaction_charge"), body.get("bearer"),
                body.get("amount"), body.get("reference"));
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

    @GetMapping("/__state/last-initialize")
    public ResponseEntity<Map<String, Object>> lastInitialize() {
        if (lastInitializeBody == null) return ResponseEntity.ok(Map.of("none", true));
        return ResponseEntity.ok(lastInitializeBody);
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

    // --- bank list / resolve / subaccount (payout flows) ---

    @GetMapping("/bank")
    public ResponseEntity<Map<String, Object>> listBanks() {
        // Minimal set used by the submit test; the real Paystack returns many more.
        return ResponseEntity.ok(Map.of(
                "status", true,
                "message", "Banks retrieved",
                "data", java.util.List.of(
                        Map.of("name", "Zenith Bank",      "code", "057"),
                        Map.of("name", "Access Bank",      "code", "044"),
                        Map.of("name", "Guaranty Trust",   "code", "058"))));
    }

    @GetMapping("/bank/resolve")
    public ResponseEntity<Map<String, Object>> resolve(@RequestParam String account_number,
                                                        @RequestParam String bank_code) {
        return ResponseEntity.ok(Map.of(
                "status", true,
                "message", "Account resolved",
                "data", Map.of(
                        "account_number", account_number,
                        "account_name", nextResolveName)));
    }

    @PostMapping("/subaccount")
    public ResponseEntity<Map<String, Object>> createSubaccount(@RequestBody Map<String, Object> body) {
        String code = "ACCT_local_" + subaccountSeq.incrementAndGet();
        subaccounts.put(code, true);
        log.info("Fake Paystack: created subaccount {} (business_name={})",
                code, body.get("business_name"));
        return ResponseEntity.ok(Map.of(
                "status", true,
                "message", "Subaccount created",
                "data", Map.of(
                        "subaccount_code", code,
                        "account_number", String.valueOf(body.getOrDefault("account_number", "")),
                        "settlement_bank", String.valueOf(body.getOrDefault("settlement_bank", "")),
                        "active", true)));
    }

    @PutMapping("/subaccount/{code}")
    public ResponseEntity<Map<String, Object>> updateSubaccount(@PathVariable String code,
                                                                 @RequestBody Map<String, Object> body) {
        Object active = body.get("active");
        if (active instanceof Boolean b) {
            subaccounts.put(code, b);
            log.info("Fake Paystack: subaccount {} active -> {}", code, b);
        }
        return ResponseEntity.ok(Map.of(
                "status", true,
                "message", "Subaccount updated",
                "data", Map.of(
                        "subaccount_code", code,
                        "active", subaccounts.getOrDefault(code, true))));
    }

    // --- test-only control endpoints ---

    @PostMapping("/__program/resolve-name")
    public ResponseEntity<Void> programResolveName(@RequestBody Map<String, String> body) {
        String name = body.get("name");
        if (name != null && !name.isBlank()) {
            nextResolveName = name;
            log.info("Fake Paystack: next resolve name = '{}'", name);
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/__state/subaccount/{code}")
    public ResponseEntity<Map<String, Object>> subaccountState(@PathVariable String code) {
        return ResponseEntity.ok(Map.of(
                "subaccount_code", code,
                "active", subaccounts.getOrDefault(code, false),
                "exists", subaccounts.containsKey(code)));
    }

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
        subaccounts.clear();
        subaccountSeq.set(0);
        nextResolveName = "Sadiq Abdullahi Musa";
        return ResponseEntity.ok().build();
    }
}
