package com.mealmove.payment.dto;

import com.mealmove.payment.model.PaymentFeeSettings;

import java.time.Instant;
import java.util.UUID;

/**
 * API view of a fee-settings row. {@code createdBy} and {@code reason} are both null on the
 * seed row and both populated on every PATCH.
 */
public record FeeSettingsResponse(
        UUID id,
        int percentBps,
        long flatFeeKobo,
        long waiveFlatBelowKobo,
        long capFeeKobo,
        String reason,
        Instant effectiveFrom,
        UUID createdBy,
        Instant createdAt
) {
    public static FeeSettingsResponse from(PaymentFeeSettings s) {
        return new FeeSettingsResponse(
                s.getId(),
                s.getPercentBps(),
                s.getFlatFeeKobo(),
                s.getWaiveFlatBelowKobo(),
                s.getCapFeeKobo(),
                s.getReason(),
                s.getEffectiveFrom(),
                s.getCreatedBy(),
                s.getCreatedAt());
    }
}
