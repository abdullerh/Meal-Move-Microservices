package com.mealmove.vendor.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public record UpdateRestaurantPackagingFeeRequest(
        @NotNull
        @DecimalMin("0")
        @DecimalMax("9999999999.99")
        BigDecimal packagingFee) {
}
