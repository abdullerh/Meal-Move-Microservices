package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One row per change to the Paystack split-fee parameters. Append-only: the current row is
 * whichever has the largest {@code effective_from}; a PATCH inserts a new row, never updates
 * an old one. See V5 migration for the semantics of each field.
 */
@Entity
@Table(name = "payment_fee_settings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PaymentFeeSettings {
    @Id private UUID id;

    @Column(name = "percent_bps",            nullable = false, updatable = false) private int percentBps;
    @Column(name = "flat_fee_kobo",          nullable = false, updatable = false) private long flatFeeKobo;
    @Column(name = "waive_flat_below_kobo",  nullable = false, updatable = false) private long waiveFlatBelowKobo;
    @Column(name = "cap_fee_kobo",           nullable = false, updatable = false) private long capFeeKobo;
    /** Null only on the seed row; non-blank, ≤300 chars, for every PATCH. */
    @Column(name = "reason", columnDefinition = "text", updatable = false)        private String reason;
    @Column(name = "effective_from",         nullable = false, updatable = false) private Instant effectiveFrom;
    /** Null for the seed row; the admin's user id for every PATCH. */
    @Column(name = "created_by",             updatable = false)                   private UUID createdBy;
    @Column(name = "created_at",             nullable = false, updatable = false) private Instant createdAt;
}
