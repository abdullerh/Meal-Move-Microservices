package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Admin-review ticket. One row per open or decided review. The 6-digit code only exists on
 * the owner's side; we keep its SHA-256 hash and compare in constant time. After 5 wrong
 * attempts or past {@link #expiresAt} the request ages out and the account stays where it was.
 */
@Entity
@Table(name = "payout_change_requests")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayoutChangeRequest {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, updatable = false)
    private PayoutChangeKind kind;

    @Column(name = "code_hash", nullable = false, length = 64, updatable = false)
    private String codeHash;

    @Column(name = "attempts_remaining", nullable = false)
    private short attemptsRemaining;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PayoutChangeStatus status;

    @Column(name = "requested_by", nullable = false, updatable = false)
    private UUID requestedBy;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "approved_by")
    private UUID approvedBy;

    @Column(name = "call_note")
    private String callNote;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
