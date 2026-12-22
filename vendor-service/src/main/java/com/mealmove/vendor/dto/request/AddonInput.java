package com.mealmove.vendor.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record AddonInput(
        @NotBlank @Size(max = 100) String name,
        @NotNull @PositiveOrZero BigDecimal priceDelta,
        boolean available) {
}
