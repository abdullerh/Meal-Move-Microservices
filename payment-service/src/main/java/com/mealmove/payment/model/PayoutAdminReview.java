package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Admin adjudication of a name-mismatch payout account. Opened only AFTER the owner has
 * already SMS-confirmed the account, so there is no code here. The owner's reason is carried
 * from the original submission for the reviewing admin's context; a call to the owner is
 * optional and recorded in call_note when made.
 */
@Entity
@Table(name = "payout_admin_reviews")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayoutAdminReview {

    @Id
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "owner_reason", nullable = false, columnDefinition = "TEXT", updatable = false)
    private String ownerReason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PayoutAdminReviewStatus status;

    @Column(name = "call_note", columnDefinition = "TEXT")
    private String callNote;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
