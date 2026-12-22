package com.mealmove.order.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One chosen add-on, snapshotted onto an order item at creation. The vendor's {@code addon_id}
 * is kept for traceability but the {@code name} and {@code price} are frozen - editing the
 * menu later cannot rewrite history. Cascaded from {@link OrderItem} with
 * {@code ON DELETE CASCADE} at the DB level.
 */
@Entity
@Table(name = "order_item_addons")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class OrderItemAddon {
    @Id @GeneratedValue(strategy = GenerationType.UUID) private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_item_id", nullable = false)
    private OrderItem orderItem;

    /** Snapshot of the vendor's addon id at order time; kept for support lookups. */
    @Column(name = "addon_id", nullable = false, updatable = false) private UUID addonId;
    @Column(nullable = false, length = 100) private String name;
    @Column(nullable = false, precision = 10, scale = 2) private BigDecimal price;
}
