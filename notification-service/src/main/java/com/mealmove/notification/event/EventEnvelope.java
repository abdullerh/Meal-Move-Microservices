package com.mealmove.notification.event;

import java.time.Instant;
import java.util.UUID;

/** Mirror of auth-server's wire envelope - do not share Java types across services. */
public record EventEnvelope<T>(UUID eventId, String eventType, Instant occurredAt,
                               String aggregateId, T payload) {}
