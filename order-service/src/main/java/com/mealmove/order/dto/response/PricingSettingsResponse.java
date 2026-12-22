package com.mealmove.order.dto.response;

import com.mealmove.order.model.PricingSettings;

import java.math.BigDecimal;

public record PricingSettingsResponse(BigDecimal serviceFeeRate,
                                      BigDecimal serviceFeeMin,
                                      BigDecimal serviceFeeMax) {
    public static PricingSettingsResponse from(PricingSettings s) {
        return new PricingSettingsResponse(s.getServiceFeeRate(), s.getServiceFeeMin(), s.getServiceFeeMax());
    }
}
