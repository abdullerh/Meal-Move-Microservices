package com.mealmove.order.dto.request;

import com.mealmove.order.enums.ZoneCategory;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalTime;

public record CreateZoneRequest(
        @NotNull
        @Min(1) @Max(32767)
        Short code,

        @NotBlank @Size(max = 200)
        String name,

        @NotNull
        ZoneCategory category,

        @NotNull
        @DecimalMin(value = "-90") @DecimalMax(value = "90")
        BigDecimal latitude,

        @NotNull
        @DecimalMin(value = "-180") @DecimalMax(value = "180")
        BigDecimal longitude,

        @NotNull
        LocalTime opensAt,

        @NotNull
        LocalTime closesAt
) {}
