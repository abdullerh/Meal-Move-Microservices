package com.mealmove.payment.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.mealmove.payment.exception.ApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Thin Paystack wrapper. The {@link RestClient} already has the bearer set (see
 * {@link com.mealmove.payment.config.PaystackClientConfig}). Every call here happens OUTSIDE
 * any DB transaction; the caller applies the result in a short tx of its own.
 *
 * <h2>Error classification</h2>
 * <ul>
 *   <li>A Paystack 4xx is the customer's data being rejected (bad email, blocked card,
 *       invalid amount band). We surface it as HTTP 422 {@code PAYMENT_REJECTED} so the
 *       customer can fix it, log Paystack's {@code message/code/type} fields (never the
 *       request body, which carries the email), and never trip the gateway's circuit
 *       breaker on customer typos.</li>
 *   <li>A Paystack 5xx, a connection failure, a read/connect timeout or an unknown host
 *       surface as HTTP 503 {@code PAYMENT_PROVIDER_UNAVAILABLE}. These ARE the signals
 *       the gateway circuit breaker is meant to react to.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaystackClient {

    private final RestClient paystackRestClient;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    public InitializeResponse initialize(InitializeRequest request) {
        ApiEnvelope env = call(() -> paystackRestClient.post()
                .uri("/transaction/initialize")
                .body(request)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, this::throwRejected)
                .onStatus(HttpStatusCode::is5xxServerError, this::throwUnavailable)
                .body(ApiEnvelope.class), "initialize");
        return env.data();
    }

    public VerifyResponse verify(String reference) {
        VerifyEnvelope env = call(() -> paystackRestClient.get()
                .uri("/transaction/verify/{reference}", reference)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, this::throwRejected)
                .onStatus(HttpStatusCode::is5xxServerError, this::throwUnavailable)
                .body(VerifyEnvelope.class), "verify/" + reference);
        return env.data();
    }

    /** Full Nigerian bank list. Paystack returns this frequently; the caller caches it. */
    public List<Bank> listBanks() {
        BankListEnvelope env = call(() -> paystackRestClient.get()
                .uri("/bank?country=nigeria&use_cursor=false&perPage=200")
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, this::throwRejected)
                .onStatus(HttpStatusCode::is5xxServerError, this::throwUnavailable)
                .body(BankListEnvelope.class), "bank-list");
        return env.data();
    }

    /** Resolve account name from a bank code + account number. Paystack-side strict validation. */
    public ResolveResponse resolveAccount(String bankCode, String accountNumber) {
        ResolveEnvelope env = call(() -> paystackRestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/bank/resolve")
                        .queryParam("account_number", accountNumber)
                        .queryParam("bank_code", bankCode)
                        .build())
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, this::throwRejected)
                .onStatus(HttpStatusCode::is5xxServerError, this::throwUnavailable)
                .body(ResolveEnvelope.class), "bank/resolve");
        return env.data();
    }

    /** Create a Paystack subaccount. percentage_charge is 0: the real split goes on initialize. */
    public SubaccountResponse createSubaccount(SubaccountCreateRequest request) {
        SubaccountEnvelope env = call(() -> paystackRestClient.post()
                .uri("/subaccount")
                .body(request)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, this::throwRejected)
                .onStatus(HttpStatusCode::is5xxServerError, this::throwUnavailable)
                .body(SubaccountEnvelope.class), "subaccount-create");
        return env.data();
    }

    /** Flip an unused subaccount to inactive. Called outside any transaction on cap-reject etc. */
    public void deactivateSubaccount(String subaccountCode) {
        call(() -> paystackRestClient.put()
                .uri("/subaccount/{code}", subaccountCode)
                .body(Map.of("active", false))
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, this::throwRejected)
                .onStatus(HttpStatusCode::is5xxServerError, this::throwUnavailable)
                .body(SubaccountEnvelope.class), "subaccount-deactivate");
    }

    private <T> T call(java.util.function.Supplier<T> op, String label) {
        try {
            T result = op.get();
            if (result == null) {
                log.warn("Paystack {} returned empty body", label);
                throw ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                        "Payments are temporarily unavailable. Please try again shortly.");
            }
            return result;
        } catch (ApiException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            // Connect/read timeout, UnknownHostException, socket reset.
            log.warn("Paystack unreachable on {}: {}", label, ex.getMessage());
            throw ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                    "Payments are temporarily unavailable. Please try again shortly.");
        } catch (Exception ex) {
            // Deserialization or other unexpected errors - treat as transient so the gateway
            // doesn't 4xx the customer; the scheduler will retry.
            log.warn("Paystack {} failed: {}", label, ex.getMessage());
            throw ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                    "Payments are temporarily unavailable. Please try again shortly.");
        }
    }

    /** 4xx: Paystack rejected the customer's request. Surface as 422 to the customer. */
    private void throwRejected(HttpRequest req, ClientHttpResponse res) throws IOException {
        PaystackError err = readError(res);
        // Deliberate: no request body, no email, no headers. Only Paystack's own classifiers.
        log.warn("Paystack {} rejected request: status={} code={} type={} paystackMessage={}",
                req.getMethod(), res.getStatusCode().value(),
                err.code(), err.type(), err.message());
        throw ApiException.unprocessable("PAYMENT_REJECTED",
                "Payment could not be started. Please check your details and try again.");
    }

    /** 5xx: Paystack itself is unhealthy. Surface as 503 so the breaker reacts. */
    private void throwUnavailable(HttpRequest req, ClientHttpResponse res) throws IOException {
        log.warn("Paystack {} returned {} {}", req.getMethod(),
                res.getStatusCode().value(), res.getStatusText());
        throw ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                "Payments are temporarily unavailable. Please try again shortly.");
    }

    private PaystackError readError(ClientHttpResponse res) {
        try {
            byte[] bytes = res.getBody().readAllBytes();
            if (bytes.length == 0) return PaystackError.empty();
            return objectMapper.readValue(new String(bytes, StandardCharsets.UTF_8), PaystackError.class);
        } catch (Exception ex) {
            // Body wasn't JSON or wasn't readable. Keep the HTTP status; drop the body.
            return PaystackError.empty();
        }
    }

    // --- request/response shapes (only the fields we actually read) ---

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InitializeRequest(String email, long amount, String reference, String currency,
                                    List<String> channels, Map<String, Object> metadata,
                                    // Part 2: split. subaccount is the restaurant's active primary.
                                    // bearer = "account" (Paystack takes its fee from Meal Move,
                                    // not from the vendor's subaccount). transaction_charge is
                                    // what Meal Move keeps off the top. All three ride together:
                                    // omit one and Paystack won't split.
                                    String subaccount, Long transaction_charge, String bearer) {

        /** Part 1 shape (no split). Keep until Part 1 paths migrate too. */
        public InitializeRequest(String email, long amount, String reference, String currency,
                                 List<String> channels, Map<String, Object> metadata) {
            this(email, amount, reference, currency, channels, metadata, null, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ApiEnvelope(boolean status, String message, InitializeResponse data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InitializeResponse(String authorization_url, String access_code, String reference) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record VerifyEnvelope(boolean status, String message, VerifyResponse data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record VerifyResponse(long id, String status, String reference, long amount,
                                 String currency, Long fees, String gateway_response,
                                 String paid_at) {}

    /** Paystack's standard 4xx error body shape. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaystackError(String status, String message, String type, String code) {
        static PaystackError empty() { return new PaystackError(null, null, null, null); }
    }

    // --- bank list / resolve / subaccount ---

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BankListEnvelope(boolean status, String message, List<Bank> data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Bank(String name, String code) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResolveEnvelope(boolean status, String message, ResolveResponse data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResolveResponse(String account_number, String account_name) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SubaccountCreateRequest(String business_name, String settlement_bank,
                                           String account_number, int percentage_charge) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SubaccountEnvelope(boolean status, String message, SubaccountResponse data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SubaccountResponse(String subaccount_code, String account_number,
                                      String settlement_bank, Boolean active) {}
}
