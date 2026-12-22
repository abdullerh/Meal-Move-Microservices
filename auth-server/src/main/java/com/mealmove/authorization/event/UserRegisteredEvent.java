// ===== UserRegisteredEvent.java =====
package com.mealmove.authorization.event;

import java.time.Instant;
import java.util.UUID;

public record UserRegisteredEvent(UUID userId, String email, String phone, String fullName,
                                  Instant occurredAt) {
}