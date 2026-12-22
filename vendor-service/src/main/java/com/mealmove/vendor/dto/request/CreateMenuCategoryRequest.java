package com.mealmove.vendor.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateMenuCategoryRequest(@NotBlank @NotNull @Size(max = 100) String name, int displayOrder) {
}
