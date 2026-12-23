package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One single-use token per account hold. The raw token lives only in the SMS and email link;
 * we keep its SHA-256 hash and compare in constant time. {@code consumed_at} is set on use so
 * the token cannot be replayed even inside its expiry window.
 */
@Entity
@Table(name = "payout_hold_cancel_tokens")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayoutHoldCancelToken {

    @Id
    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
