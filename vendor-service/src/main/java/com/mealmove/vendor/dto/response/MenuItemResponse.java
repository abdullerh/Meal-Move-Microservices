package com.mealmove.vendor.dto.response;

import com.mealmove.vendor.model.MenuItem;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record MenuItemResponse(
        UUID id, UUID categoryId, String name, String description, BigDecimal basePrice,
        boolean available, List<VariantResponse> variants, List<AddonGroupResponse> addonGroups) {

    public static MenuItemResponse from(MenuItem item) {
        return new MenuItemResponse(item.getId(), item.getCategoryId(), item.getName(), item.getDescription(),
                item.getBasePrice(), item.isAvailable(),
                item.getVariants().stream().map(VariantResponse::from).toList(),
                item.getAddonGroups().stream().map(AddonGroupResponse::from).toList());
    }
}
