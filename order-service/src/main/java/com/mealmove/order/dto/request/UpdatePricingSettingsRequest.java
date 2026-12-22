package com.mealmove.order.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;

import java.math.BigDecimal;

public record UpdatePricingSettingsRequest(
        @DecimalMin("0") @DecimalMax("1") BigDecimal serviceFeeRate,
        @DecimalMin("0") BigDecimal serviceFeeMin,
        @DecimalMin("0") BigDecimal serviceFeeMax) {
}
