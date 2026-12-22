package com.mealmove.vendor.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Mirrors Auth's UserRoleChangedEvent. Deliberately plain Strings (not Auth's Java enums) for
 * roleName/action/level - two services sharing a Kafka contract should never share Java types,
 * only the agreed-upon shape, so either side can evolve its own enum independently.
 */
public record UserRoleChangedEvent(UUID userId, String roleName, String action, UUID performedBy,
                                   String reason, String level, Instant occurredAt) {
}
