package com.mealmove.notification.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "notifications")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Notification {
    @Id @Column(nullable = false, updatable = false) private UUID id;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(nullable = false, length = 64) private String template;
    @Column(nullable = false, length = 512) private String subject;
    @Column(nullable = false) private String body;
    /** True when the body contains a one-time code; filtered from in-app and redacted after delivery. */
    @Column(name = "code_carrying", nullable = false) private boolean codeCarrying;
    @Column(nullable = false) private boolean redacted;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private NotificationStatus status;
    @Column(name = "read_at") private Instant readAt;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
}
