package com.mealmove.notification.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "notification_deliveries")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class NotificationDelivery {
    @Id @Column(nullable = false, updatable = false) private UUID id;
    @Column(name = "notification_id", nullable = false) private UUID notificationId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private Channel channel;
    @Column(length = 320) private String destination;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private DeliveryStatus status;
    @Column(nullable = false) private int attempts;
    @Column(name = "last_error") private String lastError;
    @Column(name = "next_attempt_at", nullable = false) private Instant nextAttemptAt;
    @Column(name = "sent_at") private Instant sentAt;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @UpdateTimestamp @Column(name = "updated_at", nullable = false) private Instant updatedAt;
}
