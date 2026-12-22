package com.mealmove.vendor.dto.response;

import com.mealmove.vendor.model.Addon;

import java.math.BigDecimal;
import java.util.UUID;

public record AddonResponse(UUID id, String name, BigDecimal priceDelta, boolean available) {

    public static AddonResponse from(Addon a) {
        return new AddonResponse(a.getId(), a.getName(), a.getPriceDelta(), a.isAvailable());
    }
}
