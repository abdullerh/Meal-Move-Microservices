package com.mealmove.order.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "order_items")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class OrderItem {
    @Id @GeneratedValue(strategy = GenerationType.UUID) private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "order_id", nullable = false) private CustomerOrder order;
    @Column(name = "menu_item_id", nullable = false) private UUID menuItemId;
    @Column(name = "item_name", nullable = false, length = 150) private String itemName;
    @Column(nullable = false) private int quantity;
    @Column(name = "unit_price", nullable = false, precision = 12, scale = 2) private BigDecimal unitPrice;
    @Column(name = "line_total", nullable = false, precision = 12, scale = 2) private BigDecimal lineTotal;

    /** Snapshot of the chosen variant; nullable for items without variants and for pre-V10 orders. */
    @Column(name = "variant_id",   updatable = false) private UUID   variantId;
    @Column(name = "variant_name", updatable = false, length = 50) private String variantName;

    @OneToMany(mappedBy = "orderItem", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<OrderItemAddon> addons = new ArrayList<>();

    public void addAddon(OrderItemAddon addon) {
        addons.add(addon);
        addon.setOrderItem(this);
    }
}
