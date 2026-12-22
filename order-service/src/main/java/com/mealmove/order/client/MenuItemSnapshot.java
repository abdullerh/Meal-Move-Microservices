package com.mealmove.order.client;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public record MenuItemSnapshot(UUID id, String name, BigDecimal basePrice, boolean available,
                               List<VariantSnapshot> variants) {
    public boolean hasVariants() {
        return variants != null && !variants.isEmpty();
    }

    public Optional<VariantSnapshot> findVariant(UUID variantId) {
        if (variantId == null || variants == null) return Optional.empty();
        return variants.stream().filter(v -> variantId.equals(v.id())).findFirst();
    }
}
