package com.mealmove.order.dto.request;

import com.mealmove.order.enums.ZoneCategory;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalTime;

/** All fields optional; a null field means "leave this one alone". Code is immutable
 *  (codes are never reused), so there is no way to change it here. */
public record UpdateZoneRequest(
        @Size(max = 200)
        String name,

        ZoneCategory category,

        @DecimalMin(value = "-90") @DecimalMax(value = "90")
        BigDecimal latitude,

        @DecimalMin(value = "-180") @DecimalMax(value = "180")
        BigDecimal longitude,

        LocalTime opensAt,

        LocalTime closesAt
) {}
