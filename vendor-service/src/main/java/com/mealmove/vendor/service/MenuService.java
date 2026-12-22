package com.mealmove.vendor.service;

import com.mealmove.vendor.dto.request.CreateMenuCategoryRequest;
import com.mealmove.vendor.dto.request.CreateMenuItemRequest;
import com.mealmove.vendor.dto.request.UpdateMenuItemRequest;
import com.mealmove.vendor.dto.response.MenuCategoryResponse;
import com.mealmove.vendor.dto.response.MenuItemResponse;

import java.util.List;
import java.util.UUID;

public interface MenuService {

    MenuCategoryResponse createCategory(UUID restaurantId, CreateMenuCategoryRequest request);

    List<MenuCategoryResponse> listCategories(UUID restaurantId);

    MenuItemResponse createItem(UUID restaurantId, CreateMenuItemRequest request);

    MenuItemResponse updateItem(UUID restaurantId, UUID itemId, UpdateMenuItemRequest request);

    MenuItemResponse setItemAvailability(UUID restaurantId, UUID itemId, boolean available);

    void deleteItem(UUID restaurantId, UUID itemId);

    List<MenuItemResponse> listItems(UUID restaurantId);
}
