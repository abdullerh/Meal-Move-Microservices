package com.mealmove.order.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

/** Single-row table (id = 1). Service fee = rate * food subtotal, clamped to [min, max]. */
@Entity
@Table(name = "pricing_settings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PricingSettings {

    public static final short SINGLETON_ID = 1;

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private Short id;

    @Column(name = "service_fee_rate", nullable = false, precision = 5, scale = 4)
    private BigDecimal serviceFeeRate;

    @Column(name = "service_fee_min", nullable = false, precision = 12, scale = 2)
    private BigDecimal serviceFeeMin;

    @Column(name = "service_fee_max", nullable = false, precision = 12, scale = 2)
    private BigDecimal serviceFeeMax;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
