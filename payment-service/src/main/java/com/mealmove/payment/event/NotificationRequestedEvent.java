package com.mealmove.payment.event;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Mirrors notification-service's {@code NotificationRequestedEvent} shape (field names only).
 * Exactly ONE of {@code userId} and {@code audienceRoles} is set. The {@code channels} enum
 * is encoded as a string set of {@code IN_APP|EMAIL|SMS} to avoid pulling notification-service
 * types into payment-service.
 */
public record NotificationRequestedEvent(UUID userId, Set<String> audienceRoles,
                                         Set<String> channels, String template,
                                         Map<String, String> params, Instant occurredAt) {}
