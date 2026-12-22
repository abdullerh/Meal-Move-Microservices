package com.mealmove.order.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/**
 * Delivery fee band. {@code minKm} is inclusive, {@code maxKm} is exclusive; a null
 * {@code maxKm} marks the open-ended tail band ("over X km"). An admin changing a band
 * does not touch historical orders: delivery_fee is snapshotted on the order at creation.
 */
@Entity
@Table(name = "fee_bands")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class FeeBand {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Short id;

    @Column(name = "min_km", nullable = false, precision = 6, scale = 3)
    private BigDecimal minKm;

    /** Exclusive upper bound, or null for the open-ended last band. */
    @Column(name = "max_km", precision = 6, scale = 3)
    private BigDecimal maxKm;

    @Column(name = "fee", nullable = false, precision = 12, scale = 2)
    private BigDecimal fee;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
