package com.mealmove.vendor.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

public record CreateMenuItemRequest(
        @NotNull java.util.UUID categoryId,

        @NotBlank
        @NotNull
        @Size(max = 150) String name,

        @Size(max = 1000) String description,

        @NotNull @PositiveOrZero BigDecimal basePrice,

        List<@Valid VariantInput> variants,       // empty/null = item has no variants
        List<@Valid AddonGroupInput> addonGroups) {  // empty/null = no add-ons
}
