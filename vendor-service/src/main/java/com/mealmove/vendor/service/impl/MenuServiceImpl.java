package com.mealmove.vendor.service.impl;

import com.mealmove.vendor.dto.request.*;
import com.mealmove.vendor.dto.response.AddonResponse;
import com.mealmove.vendor.dto.response.MenuCategoryResponse;
import com.mealmove.vendor.dto.response.MenuItemResponse;
import com.mealmove.vendor.dto.response.VariantResponse;
import com.mealmove.vendor.exception.ApiException;
import com.mealmove.vendor.model.*;
import com.mealmove.vendor.repository.AddonRepository;
import com.mealmove.vendor.repository.MenuCategoryRepository;
import com.mealmove.vendor.repository.MenuItemRepository;
import com.mealmove.vendor.repository.MenuItemVariantRepository;
import com.mealmove.vendor.service.MenuService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class MenuServiceImpl implements MenuService {

    private final MenuCategoryRepository categoryRepository;
    private final MenuItemRepository itemRepository;
    private final AddonRepository addonRepository;
    private final MenuItemVariantRepository variantRepository;

    @Override
    @Transactional
    public MenuCategoryResponse createCategory(UUID restaurantId, CreateMenuCategoryRequest request) {
        MenuCategory category = categoryRepository.save(MenuCategory.builder()
                .restaurantId(restaurantId)
                .name(request.name())
                .displayOrder(request.displayOrder())
                .build());
        return MenuCategoryResponse.from(category);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MenuCategoryResponse> listCategories(UUID restaurantId) {
        return categoryRepository.findByRestaurantIdOrderByDisplayOrder(restaurantId).stream()
                .map(MenuCategoryResponse::from)
                .toList();
    }

    @Override
    @Transactional
    public MenuItemResponse createItem(UUID restaurantId, CreateMenuItemRequest request) {
        requireCategoryBelongsToRestaurant(restaurantId, request.categoryId());

        MenuItem item = MenuItem.builder()
                .restaurantId(restaurantId)
                .categoryId(request.categoryId())
                .name(request.name())
                .description(request.description())
                .basePrice(request.basePrice())
                .build();

        applyVariantsAndAddons(item, request.variants(), request.addonGroups());

        return MenuItemResponse.from(itemRepository.save(item));
    }

    @Override
    @Transactional
    public MenuItemResponse updateItem(UUID restaurantId, UUID itemId, UpdateMenuItemRequest request) {
        requireCategoryBelongsToRestaurant(restaurantId, request.categoryId());
        MenuItem item = loadItem(restaurantId, itemId);

        item.setCategoryId(request.categoryId());
        item.setName(request.name());
        item.setDescription(request.description());
        item.setBasePrice(request.basePrice());
        applyVariantsAndAddons(item, request.variants(), request.addonGroups());

        return MenuItemResponse.from(item);
    }

    @Override
    @Transactional
    public MenuItemResponse setItemAvailability(UUID restaurantId, UUID itemId, boolean available) {
        MenuItem item = loadItem(restaurantId, itemId);
        item.setAvailable(available);
        return MenuItemResponse.from(item);
    }

    @Override
    @Transactional
    public AddonResponse setAddonAvailability(UUID restaurantId, UUID addonId, boolean available) {
        Addon addon = addonRepository.findById(addonId)
                .orElseThrow(() -> ApiException.notFound("ADDON_NOT_FOUND", "Add-on not found"));
        // Walk back to the owning restaurant through the add-on group -> menu item chain.
        if (!addon.getAddonGroup().getMenuItem().getRestaurantId().equals(restaurantId)) {
            throw ApiException.notFound("ADDON_NOT_FOUND", "Add-on not found");
        }
        addon.setAvailable(available);
        return AddonResponse.from(addon);
    }

    @Override
    @Transactional
    public VariantResponse setVariantAvailability(UUID restaurantId, UUID itemId, UUID variantId, boolean available) {
        MenuItemVariant variant = variantRepository.findById(variantId)
                .orElseThrow(() -> ApiException.notFound("VARIANT_NOT_FOUND", "Variant not found"));
        MenuItem item = variant.getMenuItem();
        // The variant must belong to this item AND the item must belong to this restaurant.
        // Checked separately so a mix-up never leaks another restaurant's menu via the 404 message.
        if (!item.getId().equals(itemId) || !item.getRestaurantId().equals(restaurantId)) {
            throw ApiException.notFound("VARIANT_NOT_FOUND", "Variant not found");
        }
        variant.setAvailable(available);
        return VariantResponse.from(variant);
    }

    @Override
    @Transactional
    public void deleteItem(UUID restaurantId, UUID itemId) {
        itemRepository.delete(loadItem(restaurantId, itemId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<MenuItemResponse> listItems(UUID restaurantId) {
        return itemRepository.findByRestaurantIdOrderByDisplayOrder(restaurantId).stream()
                .map(MenuItemResponse::from)
                .toList();
    }

    // ---------------------------------------------------------------------------------------

    private void applyVariantsAndAddons(MenuItem item, List<VariantInput> variantInputs,
                                        List<AddonGroupInput> groupInputs) {
        List<MenuItemVariant> variants = (variantInputs == null ? List.<VariantInput>of() : variantInputs).stream()
                .map(v -> MenuItemVariant.builder().name(v.name()).price(v.price()).isDefault(v.isDefault()).build())
                .toList();
        normalizeDefault(variants);

        List<AddonGroup> groups = (groupInputs == null ? List.<AddonGroupInput>of() : groupInputs).stream()
                .map(this::toAddonGroup)
                .toList();

        item.replaceVariantsAndAddons(variants, groups);
    }

    private AddonGroup toAddonGroup(AddonGroupInput input) {
        if (input.maxSelect() > input.addons().size()) {
            throw ApiException.badRequest("INVALID_ADDON_GROUP",
                    "maxSelect for '" + input.name() + "' can't exceed the number of add-ons offered");
        }
        AddonGroup group = AddonGroup.builder()
                .name(input.name())
                .minSelect(input.minSelect())
                .maxSelect(input.maxSelect())
                .build();
        input.addons().forEach(a -> group.addAddon(Addon.builder()
                .name(a.name())
                .priceDelta(a.priceDelta())
                .available(a.available())
                .build()));
        return group;
    }

    /** At most one variant can be the default; if none was marked, the first one becomes it. */
    private void normalizeDefault(List<MenuItemVariant> variants) {
        if (variants.isEmpty()) {
            return;
        }
        boolean hasDefault = variants.stream().anyMatch(MenuItemVariant::isDefault);
        if (!hasDefault) {
            variants.get(0).setDefault(true);
            return;
        }
        boolean[] seen = {false};
        variants.forEach(v -> {
            if (v.isDefault() && seen[0]) {
                v.setDefault(false);
            } else if (v.isDefault()) {
                seen[0] = true;
            }
        });
    }

    private void requireCategoryBelongsToRestaurant(UUID restaurantId, UUID categoryId) {
        boolean belongs = categoryRepository.findByRestaurantIdOrderByDisplayOrder(restaurantId).stream()
                .anyMatch(c -> c.getId().equals(categoryId));
        if (!belongs) {
            throw ApiException.badRequest("INVALID_CATEGORY", "That category doesn't belong to this restaurant");
        }
    }

    private MenuItem loadItem(UUID restaurantId, UUID itemId) {
        MenuItem item = itemRepository.findWithDetailsById(itemId)
                .orElseThrow(() -> ApiException.notFound("ITEM_NOT_FOUND", "Menu item not found"));
        if (!item.getRestaurantId().equals(restaurantId)) {
            throw ApiException.notFound("ITEM_NOT_FOUND", "Menu item not found");
        }
        return item;
    }
}
