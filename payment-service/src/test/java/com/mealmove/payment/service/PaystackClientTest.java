package com.mealmove.payment.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mealmove.payment.exception.ApiException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

/**
 * Covers the Paystack error classification: 4xx is customer-rejected (422), 5xx and
 * I/O are provider-down (503). Also proves the sensitive fields - email, request body -
 * never appear in any log line, so the privacy requirement is checked, not assumed.
 */
class PaystackClientTest {

    private static final String SENSITIVE_EMAIL = "e2e-privacy-check@example.com";

    private final ObjectMapper om = JsonMapper.builder().build();
    private final Logger clientLogger = (Logger) LoggerFactory.getLogger(PaystackClient.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private RestClient.Builder builder;
    private MockRestServiceServer server;
    private PaystackClient client;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new PaystackClient(builder.build(), om);

        appender.setContext((ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory());
        appender.start();
        clientLogger.addAppender(appender);
        clientLogger.setLevel(Level.TRACE);
    }

    @AfterEach
    void tearDown() {
        clientLogger.detachAppender(appender);
        appender.stop();
    }

    // =========================================================================
    // Classification
    // =========================================================================

    @Test
    void paystack_4xx_with_validation_body_maps_to_422_PAYMENT_REJECTED() {
        server.expect(requestTo("/transaction/initialize"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("""
                                {"status":false,
                                 "message":"\\"email\\" must be a valid email",
                                 "meta":{"nextStep":"Fix the email."},
                                 "type":"validation_error",
                                 "code":"invalid_params"}
                                """));

        ApiException ex = assertThrows(ApiException.class, () -> client.initialize(initReq()));

        assertEquals(422, ex.getStatus().value());
        assertEquals("PAYMENT_REJECTED", ex.getCode());
    }

    @Test
    void paystack_4xx_with_empty_body_also_maps_to_422_PAYMENT_REJECTED_without_NPE() {
        server.expect(requestTo("/transaction/initialize"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST));

        ApiException ex = assertThrows(ApiException.class, () -> client.initialize(initReq()));

        assertEquals(422, ex.getStatus().value());
        assertEquals("PAYMENT_REJECTED", ex.getCode());
    }

    @Test
    void paystack_5xx_maps_to_503_PAYMENT_PROVIDER_UNAVAILABLE() {
        server.expect(requestTo("/transaction/initialize"))
                .andRespond(withServerError().body("something broke"));

        ApiException ex = assertThrows(ApiException.class, () -> client.initialize(initReq()));

        assertEquals(503, ex.getStatus().value());
        assertEquals("PAYMENT_PROVIDER_UNAVAILABLE", ex.getCode());
    }

    @Test
    void paystack_connection_failure_maps_to_503_PAYMENT_PROVIDER_UNAVAILABLE() {
        // Any I/O-level failure the request factory throws becomes ResourceAccessException.
        server.expect(requestTo("/transaction/verify/MM-X-1"))
                .andRespond(req -> {
                    throw new ResourceAccessException("connect timed out");
                });

        ApiException ex = assertThrows(ApiException.class, () -> client.verify("MM-X-1"));

        assertEquals(503, ex.getStatus().value());
        assertEquals("PAYMENT_PROVIDER_UNAVAILABLE", ex.getCode());
    }

    @Test
    void verify_4xx_also_maps_to_422() {
        server.expect(requestTo("/transaction/verify/MM-X-1"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("""
                                {"status":false,"message":"Transaction reference not found",
                                 "type":"api_error","code":"not_found"}
                                """));

        ApiException ex = assertThrows(ApiException.class, () -> client.verify("MM-X-1"));
        assertEquals(422, ex.getStatus().value());
        assertEquals("PAYMENT_REJECTED", ex.getCode());
    }

    // =========================================================================
    // Privacy: the email and request body never appear in a log line
    // =========================================================================

    @Test
    void log_line_for_4xx_contains_paystack_code_and_type_but_NEVER_the_email() {
        server.expect(requestTo("/transaction/initialize"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("""
                                {"status":false,
                                 "message":"\\"email\\" must be a valid email",
                                 "type":"validation_error",
                                 "code":"invalid_params"}
                                """));

        assertThrows(ApiException.class, () -> client.initialize(initReq()));

        List<ILoggingEvent> events = appender.list;
        assertFalse(events.isEmpty(), "paystack client must log on 4xx");
        for (ILoggingEvent e : events) {
            String formatted = e.getFormattedMessage();
            assertFalse(formatted.contains(SENSITIVE_EMAIL),
                    "log line must NEVER include the customer's email: " + formatted);
            assertFalse(formatted.contains("MM-privacy-check-ref"),
                    "log line must NEVER include the full reference body: " + formatted);
        }
        // But Paystack's own classifier fields ARE expected, so the error is diagnosable.
        boolean sawCode = events.stream().anyMatch(e ->
                e.getFormattedMessage().contains("invalid_params"));
        boolean sawType = events.stream().anyMatch(e ->
                e.getFormattedMessage().contains("validation_error"));
        assertTrue(sawCode, "Paystack code should be logged for diagnosis");
        assertTrue(sawType, "Paystack type should be logged for diagnosis");
    }

    private PaystackClient.InitializeRequest initReq() {
        return new PaystackClient.InitializeRequest(
                SENSITIVE_EMAIL, 500_000L, "MM-privacy-check-ref", "NGN",
                List.of("card"), Map.of("orderId", "x"));
    }
}
