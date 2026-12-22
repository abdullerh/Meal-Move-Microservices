package com.mealmove.notification.event;

import java.time.Instant;
import java.util.UUID;

/** Mirror of auth-server's UserRegisteredEvent. */
public record UserRegisteredEvent(UUID userId, String email, String phone, String fullName,
                                  Instant occurredAt) {}
