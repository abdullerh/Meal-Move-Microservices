package com.mealmove.notification.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Mirror of auth-server's wire record. Values on {@code action}: GRANTED or REVOKED.
 * Do not share the Java type across services - only the agreed shape.
 */
public record UserRoleChangedEvent(UUID userId, String roleName, String action,
                                   UUID performedBy, String reason, String level, Instant occurredAt) {}
