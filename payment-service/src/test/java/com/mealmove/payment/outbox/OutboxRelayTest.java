package com.mealmove.payment.outbox;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Covers the one-time-code audit rule: a {@code notification-requested} outbox row whose
 * inner template is in {@link OutboxRelay#CODE_CARRYING_TEMPLATES} must be detected so the
 * relay deletes it after sending, instead of marking it published. The actual deletion vs
 * stamp is covered end-to-end in integration; this test pins the classifier itself.
 */
class OutboxRelayTest {

    private final ObjectMapper om = JsonMapper.builder().build();

    private OutboxRelay relay() {
        OutboxRelay r = new OutboxRelay(null, null, null, null, om);
        return r;
    }

    private static OutboxEvent envelope(String topic, String template) {
        String payload = template == null
                ? """
                  {"eventId":"%s","payload":{},"eventType":"X","occurredAt":"2026-12-23T10:00:00Z","aggregateId":"a"}
                  """.formatted(UUID.randomUUID())
                : """
                  {"eventId":"%s","payload":{"template":"%s"},"eventType":"NotificationRequestedEvent","occurredAt":"2026-12-23T10:00:00Z","aggregateId":"a"}
                  """.formatted(UUID.randomUUID(), template);
        return OutboxEvent.builder()
                .eventId(UUID.randomUUID())
                .aggregateType("User")
                .aggregateId("a")
                .eventType("NotificationRequestedEvent")
                .topic(topic)
                .payload(payload)
                .build();
    }

    @Test
    void PAYOUT_CHANGE_REQUESTED_notification_is_code_carrying() {
        assertTrue(relay().isCodeCarrying(envelope("notification-requested", "PAYOUT_CHANGE_REQUESTED")));
    }

    @Test
    void OTP_CODE_notification_is_code_carrying() {
        assertTrue(relay().isCodeCarrying(envelope("notification-requested", "OTP_CODE")));
    }

    @Test
    void other_template_is_not_code_carrying() {
        assertFalse(relay().isCodeCarrying(envelope("notification-requested", "PAYOUT_ACCOUNT_ADDED")));
    }

    @Test
    void event_on_a_different_topic_is_never_code_carrying_even_if_payload_claims_a_code_template() {
        // A business event that happens to contain a template field must not be mistaken
        // for a notification - only notification-requested rows get the delete treatment.
        OutboxEvent event = OutboxEvent.builder()
                .eventId(UUID.randomUUID())
                .aggregateType("Order")
                .aggregateId("x")
                .eventType("PaymentSucceededEvent")
                .topic("payment-succeeded")
                .payload("""
                        {"payload":{"template":"PAYOUT_CHANGE_REQUESTED"}}
                        """)
                .build();
        assertFalse(relay().isCodeCarrying(event));
    }

    @Test
    void malformed_payload_is_treated_as_not_code_carrying() {
        OutboxEvent event = OutboxEvent.builder()
                .eventId(UUID.randomUUID())
                .aggregateType("User")
                .aggregateId("a")
                .eventType("NotificationRequestedEvent")
                .topic("notification-requested")
                .payload("{broken json")
                .build();
        assertFalse(relay().isCodeCarrying(event));
    }

    @Test
    void payload_without_template_is_not_code_carrying() {
        assertFalse(relay().isCodeCarrying(envelope("notification-requested", null)));
    }
}
