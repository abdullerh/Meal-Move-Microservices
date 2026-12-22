package com.mealmove.order.dto.response;

import com.mealmove.order.enums.ZoneCategory;

import java.math.BigDecimal;
import java.time.LocalTime;

public record ZoneResponse(
        short code,
        String name,
        ZoneCategory category,
        BigDecimal latitude,
        BigDecimal longitude,
        LocalTime opensAt,
        LocalTime closesAt,
        boolean openNow,
        boolean active
) {}
