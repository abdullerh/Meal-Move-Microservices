package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

/**
 * Dedupe key built from Paystack's {@code event + ":" + data.id} (or
 * {@code event + ":ref:" + data.reference} if {@code data.id} is missing). The PK on
 * {@code dedupe_key} makes a replay a {@link org.springframework.dao.DataIntegrityViolationException}
 * that we catch and treat as a no-op.
 */
@Entity
@Table(name = "processed_webhooks")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ProcessedWebhook {
    @Id @Column(name = "dedupe_key", nullable = false, updatable = false) private String dedupeKey;
    @CreationTimestamp @Column(name = "received_at", nullable = false, updatable = false) private Instant receivedAt;
}
