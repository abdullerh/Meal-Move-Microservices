package com.mealmove.order.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Mirrors payment-service's {@code PayoutReadyChangedEvent}: field names and types must
 * match, since Kafka carries the JSON by shape. Only the fields the consumer needs; a
 * future field on the producer side is tolerated by Jackson (envelope + default ignore).
 */
public record PayoutReadyChangedEvent(UUID restaurantId, boolean ready, Instant occurredAt) {}
