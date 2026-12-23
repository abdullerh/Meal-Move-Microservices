package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One row per Paystack subaccount tied to a restaurant. Every submission creates a Paystack
 * subaccount, so {@code subaccount_code} is non-null from the start. The partial unique index
 * {@code ux_payout_primary_per_restaurant} enforces at most one {@code is_primary = true} row
 * per restaurant. Only accounts with {@code status = ACTIVE} may be used on initialize.
 */
@Entity
@Table(name = "restaurant_payout_accounts")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RestaurantPayoutAccount {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Column(name = "bank_name", nullable = false, length = 100)
    private String bankName;

    @Column(name = "bank_code", nullable = false, length = 10)
    private String bankCode;

    @Column(name = "account_last4", nullable = false, length = 4)
    private String accountLast4;

    @Column(name = "account_name", nullable = false, length = 200)
    private String accountName;

    @Column(name = "subaccount_code", nullable = false, length = 50)
    private String subaccountCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PayoutAccountStatus status;

    @Column(name = "is_primary", nullable = false)
    @Builder.Default
    private boolean primary = false;

    /** The owner's typed reason when the name mismatched at submit time. Null otherwise. */
    @Column(name = "owner_submitted_reason", columnDefinition = "TEXT")
    private String ownerSubmittedReason;

    /** Set when the owner SMS-confirms. Null while still PENDING_OWNER_CONFIRMATION. */
    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    /** When the 24-hour activation or removal hold ends. Null outside a hold. */
    @Column(name = "hold_until")
    private Instant holdUntil;

    /** When this row is a replacement, the sibling ACTIVE account it takes over from. */
    @Column(name = "replaces_account_id")
    private UUID replacesAccountId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
