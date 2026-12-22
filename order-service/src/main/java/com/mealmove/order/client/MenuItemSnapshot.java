package com.mealmove.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Menu item as served by vendor-service. {@code variants} and {@code addonGroups} may be null
 * or empty - both are snapshotted here so order creation can validate and price the request
 * without a second hop. An unknown JSON field (e.g. a vendor-side display_order addition)
 * is ignored instead of breaking order creation.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MenuItemSnapshot(UUID id, String name, BigDecimal basePrice, boolean available,
                               List<VariantSnapshot> variants,
                               List<AddonGroupSnapshot> addonGroups) {
    public boolean hasVariants() {
        return variants != null && !variants.isEmpty();
    }

    public Optional<VariantSnapshot> findVariant(UUID variantId) {
        if (variantId == null || variants == null) return Optional.empty();
        return variants.stream().filter(v -> variantId.equals(v.id())).findFirst();
    }

    public List<AddonGroupSnapshot> groups() {
        return addonGroups == null ? List.of() : addonGroups;
    }

    /** First add-on group that contains the given addonId, or empty if none does. */
    public Optional<AddonGroupSnapshot> findAddonGroupFor(UUID addonId) {
        if (addonId == null) return Optional.empty();
        for (AddonGroupSnapshot g : groups()) {
            if (g.findAddon(addonId).isPresent()) return Optional.of(g);
        }
        return Optional.empty();
    }
}
