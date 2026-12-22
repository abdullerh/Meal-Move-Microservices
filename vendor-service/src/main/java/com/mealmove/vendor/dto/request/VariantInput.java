package com.mealmove.vendor.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record VariantInput(
        @NotBlank @Size(max = 50) String name,
        @NotNull @PositiveOrZero BigDecimal price,
        boolean isDefault) {
}
