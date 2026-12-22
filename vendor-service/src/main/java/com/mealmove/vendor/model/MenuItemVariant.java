package com.mealmove.vendor.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "menu_item_variants")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MenuItemVariant {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "menu_item_id", updatable = false)
    @Setter(AccessLevel.NONE)
    private MenuItem menuItem;

    @Column(nullable = false, length = 50)
    private String name;

    /** Absolute price - replaces the item's base_price once it has any variants. */
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal price;

    @Column(name = "is_default", nullable = false)
    @Builder.Default
    private boolean isDefault = false;

    /** Staff can hide a variant (e.g. "Large sold out") without removing it from the menu. */
    @Column(name = "is_available", nullable = false)
    @Builder.Default
    private boolean available = true;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private int displayOrder = 0;

    void attachTo(MenuItem item) {
        this.menuItem = item;
    }
}
