package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Per-order recovery slice against a {@link VendorDebt}. Step c only ships the schema and
 * entity; the planner (step d) writes RESERVED rows at initialize, and the attempt-outcome
 * listener (step e) resolves them to RECOVERED / RELEASED / REVERSED.
 */
@Entity
@Table(name = "vendor_debt_recoveries")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class VendorDebtRecovery {
    @Id private UUID id;
    @Column(name = "vendor_debt_id",     nullable = false, updatable = false) private UUID vendorDebtId;
    @Column(name = "payment_attempt_id", nullable = false, updatable = false) private UUID paymentAttemptId;
    @Column(name = "amount_kobo",        nullable = false)                    private long amountKobo;
    @Column(name = "installment_index",  nullable = false)                    private short installmentIndex;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)                                     private VendorDebtRecoveryStatus status;

    @Column(name = "created_at",         nullable = false, updatable = false) private Instant createdAt;
    @Column(name = "updated_at",         nullable = false)                    private Instant updatedAt;
    @Column(name = "finalized_at")                                            private Instant finalizedAt;

    @Version @Column(nullable = false) private long version;
}
