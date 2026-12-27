package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One row per refund attempt against a {@link PaymentAttempt}. Whole-order only (the
 * unique index on {@code payment_attempt_id} prevents a second row for the same attempt).
 * The CHECK constraints in V8 mirror the enums; Hibernate persists the enums as strings.
 */
@Entity
@Table(name = "refunds")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Refund {
    @Id private UUID id;

    @Column(name = "payment_attempt_id", nullable = false, updatable = false)
    private UUID paymentAttemptId;

    @Column(name = "amount_kobo", nullable = false)
    private long amountKobo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, updatable = false)
    private RefundReason reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RefundStatus status;

    @Column(name = "paystack_refund_id", length = 100)
    private String paystackRefundId;

    @Column(nullable = false)
    private boolean adopted;

    @Column(name = "attempt_count", nullable = false)
    private short attemptCount;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    @Column(name = "failure_code", length = 100)
    private String failureCode;

    @Column(name = "failure_message", columnDefinition = "text")
    private String failureMessage;

    /** Timestamp of the last SUPERADMIN+FINANCE alert raised about this row; drives the 24h ON_HOLD re-alert. */
    @Column(name = "last_alerted_at")
    private Instant lastAlertedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "finalized_at")
    private Instant finalizedAt;

    @Version
    @Column(nullable = false)
    private long version;
}
