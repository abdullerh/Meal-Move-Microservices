package com.mealmove.notification.inbox;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "processed_events")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ProcessedEvent {
    @Id @Column(name = "event_id", nullable = false, updatable = false) private UUID eventId;
    @CreationTimestamp @Column(name = "processed_at", nullable = false, updatable = false) private Instant processedAt;
}
