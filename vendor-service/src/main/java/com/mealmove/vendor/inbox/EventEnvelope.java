package com.mealmove.vendor.inbox;

import java.time.Instant;
import java.util.UUID;

/**
 * Wire shape of every event auth-server and order-service emit: the envelope identifies
 * the delivery (eventId, eventType, occurredAt, aggregateId) while {@code payload} carries
 * the domain record. Consumers read {@link #eventId()} for dedup and {@link #payload()}
 * for business data. Mirrors the producer-side record - never share Java types across
 * services, only the agreed shape.
 */
public record EventEnvelope<T>(UUID eventId, String eventType, Instant occurredAt, String aggregateId, T payload) {}
