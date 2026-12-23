package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Tracks a single 6-digit SMS code sent to a restaurant owner to confirm a new, replacement
 * or removal payout account. The raw code only exists on the owner's handset; we keep its
 * SHA-256 hash and compare in constant time.
 * <p>
 * Lifecycle: starts OPEN; resend-code rotates the hash and resets attempts/expiry while still
 * OPEN (or within 24 hours of expiry). CONSUMED on correct code. EXPIRED when attempts hit 0
 * or the 24-hour auto-reject cutoff elapses. REJECTED and CANCELLED mirror the account.
 */
@Entity
@Table(name = "payout_confirmations")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayoutConfirmation {

    @Id
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private PayoutConfirmationKind kind;

    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;

    @Column(name = "attempts_remaining", nullable = false)
    private short attemptsRemaining;

    @Column(name = "resends_used", nullable = false)
    @Builder.Default
    private short resendsUsed = 0;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PayoutConfirmationStatus status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
