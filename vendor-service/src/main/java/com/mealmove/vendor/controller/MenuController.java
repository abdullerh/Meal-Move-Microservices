package com.mealmove.vendor.controller;

import com.mealmove.vendor.dto.request.CreateMenuCategoryRequest;
import com.mealmove.vendor.dto.request.CreateMenuItemRequest;
import com.mealmove.vendor.dto.request.UpdateMenuItemRequest;
import com.mealmove.vendor.dto.response.AddonResponse;
import com.mealmove.vendor.dto.response.MenuCategoryResponse;
import com.mealmove.vendor.dto.response.MenuItemResponse;
import com.mealmove.vendor.dto.response.VariantResponse;
import com.mealmove.vendor.service.MenuService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/restaurants/{restaurantId}/menu")
@RequiredArgsConstructor
public class MenuController {

    private final MenuService menuService;

    @PostMapping("/categories")
    @PreAuthorize("hasRole('SUPERADMIN') or @restaurantAccess.isStaff(#restaurantId, authentication)")
    @ResponseStatus(HttpStatus.CREATED)
    public MenuCategoryResponse createCategory(@PathVariable UUID restaurantId,
                                               @Valid @RequestBody CreateMenuCategoryRequest request) {
        return menuService.createCategory(restaurantId, request);
    }

    @GetMapping("/categories")
    public List<MenuCategoryResponse> listCategories(@PathVariable UUID restaurantId) {
        return menuService.listCategories(restaurantId);
    }

    @PostMapping("/items")
    @PreAuthorize("hasRole('SUPERADMIN') or @restaurantAccess.isStaff(#restaurantId, authentication)")
    @ResponseStatus(HttpStatus.CREATED)
    public MenuItemResponse createItem(@PathVariable UUID restaurantId,
                                       @Valid @RequestBody CreateMenuItemRequest request) {
        return menuService.createItem(restaurantId, request);
    }

    @GetMapping("/items")
    public List<MenuItemResponse> listItems(@PathVariable UUID restaurantId) {
        return menuService.listItems(restaurantId);
    }

    @PutMapping("/items/{itemId}")
    @PreAuthorize("hasRole('SUPERADMIN') or @restaurantAccess.isStaff(#restaurantId, authentication)")
    public MenuItemResponse updateItem(@PathVariable UUID restaurantId, @PathVariable UUID itemId,
                                       @Valid @RequestBody UpdateMenuItemRequest request) {
        return menuService.updateItem(restaurantId, itemId, request);
    }

    @PatchMapping("/items/{itemId}/availability")
    @PreAuthorize("hasRole('SUPERADMIN') or @restaurantAccess.isStaff(#restaurantId, authentication)")
    public MenuItemResponse setAvailability(@PathVariable UUID restaurantId, @PathVariable UUID itemId,
                                            @RequestParam boolean available) {
        return menuService.setItemAvailability(restaurantId, itemId, available);
    }

    @DeleteMapping("/items/{itemId}")
    @PreAuthorize("hasRole('SUPERADMIN') or @restaurantAccess.isStaff(#restaurantId, authentication)")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteItem(@PathVariable UUID restaurantId, @PathVariable UUID itemId) {
        menuService.deleteItem(restaurantId, itemId);
    }

    @PatchMapping("/addons/{addonId}/availability")
    @PreAuthorize("hasRole('SUPERADMIN') or @restaurantAccess.isStaff(#restaurantId, authentication)")
    public AddonResponse setAddonAvailability(@PathVariable UUID restaurantId, @PathVariable UUID addonId,
                                              @RequestParam boolean available) {
        return menuService.setAddonAvailability(restaurantId, addonId, available);
    }

    @PatchMapping("/items/{itemId}/variants/{variantId}/availability")
    @PreAuthorize("hasRole('SUPERADMIN') or @restaurantAccess.isStaff(#restaurantId, authentication)")
    public VariantResponse setVariantAvailability(@PathVariable UUID restaurantId, @PathVariable UUID itemId,
                                                  @PathVariable UUID variantId, @RequestParam boolean available) {
        return menuService.setVariantAvailability(restaurantId, itemId, variantId, available);
    }
}
