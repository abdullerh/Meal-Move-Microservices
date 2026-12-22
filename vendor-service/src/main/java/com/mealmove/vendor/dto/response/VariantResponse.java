package com.mealmove.vendor.dto.response;

import com.mealmove.vendor.model.MenuItemVariant;

import java.math.BigDecimal;
import java.util.UUID;

public record VariantResponse(UUID id, String name, BigDecimal price, boolean isDefault, boolean available) {

    public static VariantResponse from(MenuItemVariant v) {
        return new VariantResponse(v.getId(), v.getName(), v.getPrice(), v.isDefault(), v.isAvailable());
    }
}
