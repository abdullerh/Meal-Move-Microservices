package com.mealmove.vendor.model;

import jakarta.persistence.*;
import lombok.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** e.g. "Toppings" (min 0, max 3) or "Choice of sauce" (min 1, max 1 = required single choice). */
@Entity
@Table(name = "addon_groups")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AddonGroup {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "menu_item_id", updatable = false)
    @Setter(AccessLevel.NONE)
    private MenuItem menuItem;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "min_select", nullable = false)
    @Builder.Default
    private int minSelect = 0;

    @Column(name = "max_select", nullable = false)
    private int maxSelect;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private int displayOrder = 0;

    @OneToMany(mappedBy = "addonGroup", cascade = CascadeType.ALL, orphanRemoval = true)
    @Setter(AccessLevel.NONE)
    @Builder.Default
    private List<Addon> addons = new ArrayList<>();

    void attachTo(MenuItem item) {
        this.menuItem = item;
    }

    public void addAddon(Addon addon) {
        addon.attachTo(this);
        addons.add(addon);
    }
}
