package com.mealmove.order.dto.response;

import com.mealmove.order.model.FeeBand;

import java.math.BigDecimal;

public record FeeBandResponse(short id, BigDecimal minKm, BigDecimal maxKm, BigDecimal fee) {
    public static FeeBandResponse from(FeeBand band) {
        return new FeeBandResponse(band.getId(), band.getMinKm(), band.getMaxKm(), band.getFee());
    }
}
