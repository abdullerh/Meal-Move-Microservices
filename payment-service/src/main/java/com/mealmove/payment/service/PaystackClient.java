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

import java.util.List;
import java.util.Map;

/**
 * Thin Paystack wrapper. The {@link RestClient} already has the bearer set (see
 * {@link com.mealmove.payment.config.PaystackClientConfig}). Every call here happens OUTSIDE
 * any DB transaction; the caller applies the result in a short tx of its own.
 *
 * <p>Timeouts and 5xx surface as {@link ApiException#serviceUnavailable} with code
 * {@code PAYMENT_PROVIDER_UNAVAILABLE} - plan.md Part 5 says Paystack-down at initialize
 * returns 503 and we don't retry automatically.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaystackClient {

    private final RestClient paystackRestClient;

    public InitializeResponse initialize(InitializeRequest request) {
        ApiEnvelope env = call(() -> paystackRestClient.post()
                .uri("/transaction/initialize")
                .body(request)
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::throwUnavailable)
                .body(ApiEnvelope.class), "initialize");
        return env.data();
    }

    public VerifyResponse verify(String reference) {
        VerifyEnvelope env = call(() -> paystackRestClient.get()
                .uri("/transaction/verify/{reference}", reference)
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::throwUnavailable)
                .body(VerifyEnvelope.class), "verify/" + reference);
        return env.data();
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
            log.warn("Paystack unreachable on {}: {}", label, ex.getMessage());
            throw ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                    "Payments are temporarily unavailable. Please try again shortly.");
        } catch (Exception ex) {
            log.warn("Paystack {} failed: {}", label, ex.getMessage());
            throw ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                    "Payments are temporarily unavailable. Please try again shortly.");
        }
    }

    private void throwUnavailable(HttpRequest req, ClientHttpResponse res) throws java.io.IOException {
        log.warn("Paystack returned {} {}", res.getStatusCode().value(), res.getStatusText());
        throw ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                "Payments are temporarily unavailable. Please try again shortly.");
    }

    // --- request/response shapes (only the fields we actually read) ---

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InitializeRequest(String email, long amount, String reference, String currency,
                                     List<String> channels, Map<String, Object> metadata) {}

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
}
