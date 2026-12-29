package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One debt the vendor owes Meal Move because we refunded a customer on their behalf.
 * Created when the refund-requested event arrives (status {@link VendorDebtStatus#AWAITING_REFUND});
 * flips to {@link VendorDebtStatus#OPEN} when the refund REFUNDED or {@link VendorDebtStatus#CANCELLED}
 * on refund FAILED. Recovery happens on later orders via {@link VendorDebtRecovery}.
 */
@Entity
@Table(name = "vendor_debts")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class VendorDebt {
    @Id private UUID id;
    @Column(name = "restaurant_id", nullable = false, updatable = false) private UUID restaurantId;
    @Column(name = "order_id",      nullable = false, updatable = false) private UUID orderId;
    @Column(name = "refund_id",     nullable = false, updatable = false) private UUID refundId;
    @Column(name = "original_kobo", nullable = false, updatable = false) private long originalKobo;
    @Column(name = "outstanding_kobo", nullable = false)                 private long outstandingKobo;
    @Column(name = "reserved_kobo", nullable = false)                    private long reservedKobo;
    @Column(name = "installment_index", nullable = false)                private short installmentIndex;

    @Enumerated(EnumType.STRING)
    @Column(name = "speedup", length = 16)                                private VendorDebtSpeedup speedup;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)                                private VendorDebtStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, updatable = false)             private RefundReason reason;

    @Column(name = "created_at",   nullable = false, updatable = false) private Instant createdAt;
    @Column(name = "updated_at",   nullable = false)                    private Instant updatedAt;
    @Column(name = "finalized_at")                                      private Instant finalizedAt;

    @Version @Column(nullable = false) private long version;
}
