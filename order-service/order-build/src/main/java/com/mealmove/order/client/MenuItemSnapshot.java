package com.mealmove.order.client;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record MenuItemSnapshot(UUID id, String name, BigDecimal basePrice, boolean available, List<Object> variants) {
    public boolean hasVariants() {
        return variants != null && !variants.isEmpty();
    }
}
