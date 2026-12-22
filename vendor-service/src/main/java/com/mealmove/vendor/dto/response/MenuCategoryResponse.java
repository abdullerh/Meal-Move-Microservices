package com.mealmove.vendor.dto.response;

import com.mealmove.vendor.model.MenuCategory;

import java.util.UUID;

public record MenuCategoryResponse(UUID id, String name, int displayOrder) {

    public static MenuCategoryResponse from(MenuCategory c) {
        return new MenuCategoryResponse(c.getId(), c.getName(), c.getDisplayOrder());
    }
}
