package com.mealmove.order.outbox;

import java.time.Instant;
import java.util.UUID;

/**
 * Wire shape for every event we emit: the envelope's own fields identify and version the
 * delivery, while {@code payload} carries the domain record. Consumers read {@link #eventId()}
 * for dedup and {@link #payload()} for business data.
 */
public record EventEnvelope<T>(UUID eventId, String eventType, Instant occurredAt, String aggregateId, T payload) {}
