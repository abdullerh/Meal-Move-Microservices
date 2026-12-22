package com.mealmove.order.outbox;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "outbox_events")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class OutboxEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "event_id", nullable = false, unique = true, updatable = false) private UUID eventId;
    @Column(name = "aggregate_type", nullable = false, length = 50, updatable = false) private String aggregateType;
    @Column(name = "aggregate_id", nullable = false, length = 100, updatable = false) private String aggregateId;
    @Column(name = "event_type", nullable = false, length = 100, updatable = false) private String eventType;
    @Column(nullable = false, length = 100, updatable = false) private String topic;
    /** Envelope JSON (eventId, eventType, occurredAt, aggregateId, payload). Stored as jsonb. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false, updatable = false) private String payload;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @Column(name = "published_at") private Instant publishedAt;
    @Column(nullable = false) private int attempts;
    @Column(name = "last_error", columnDefinition = "text") private String lastError;
    /** W3C traceparent snapshot from the originating request, or null outside a trace context. */
    @Column(name = "traceparent", length = 55, updatable = false) private String traceparent;
}
