package com.mealmove.payment.outbox;

import java.time.Instant;
import java.util.UUID;

/**
 * Wire shape for every event we emit: the envelope identifies and dates the delivery,
 * while {@code payload} carries the domain record.
 */
public record EventEnvelope<T>(UUID eventId, String eventType, Instant occurredAt, String aggregateId, T payload) {}
