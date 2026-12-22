package com.mealmove.order.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public record NearestZoneRequest(
        @NotNull
        @DecimalMin(value = "-90",  message = "latitude must be between -90 and 90")
        @DecimalMax(value = "90",   message = "latitude must be between -90 and 90")
        BigDecimal latitude,

        @NotNull
        @DecimalMin(value = "-180", message = "longitude must be between -180 and 180")
        @DecimalMax(value = "180",  message = "longitude must be between -180 and 180")
        BigDecimal longitude
) {}
