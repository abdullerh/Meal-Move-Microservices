package com.mealmove.authorization.event;

import com.mealmove.authorization.enums.AuditAction;

import java.time.Instant;
import java.util.UUID;

/** Published whenever a role is granted or revoked - e.g. a vendor/rider application is approved. */
public record UserRoleChangedEvent(UUID userId, String roleName, AuditAction action,
                                   UUID performedBy, String reason, String level, Instant occurredAt) {
}
