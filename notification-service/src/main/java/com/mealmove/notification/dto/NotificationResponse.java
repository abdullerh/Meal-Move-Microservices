package com.mealmove.notification.dto;

import com.mealmove.notification.model.Notification;

import java.time.Instant;
import java.util.UUID;

/** In-app view of one notification. Code-carrying rows are never returned here. */
public record NotificationResponse(UUID id, String template, String subject, String body,
                                   Instant readAt, Instant createdAt) {
    public static NotificationResponse from(Notification n) {
        return new NotificationResponse(n.getId(), n.getTemplate(), n.getSubject(), n.getBody(),
                n.getReadAt(), n.getCreatedAt());
    }
}
