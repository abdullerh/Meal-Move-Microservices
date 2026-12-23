package com.mealmove.payment.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * SUPERADMIN-only payload for {@code PATCH /api/v1/admin/payouts/fees/current}. Every field
 * is required; a fresh row is appended and becomes the live settings immediately.
 *
 * <p>Guardrails: percent ≤ 5% (500 bps), flat ≤ ₦500, cap ≤ ₦5,000; the cross-field
 * cap ≥ flat check (also enforced by the DB) runs in the service and returns 400
 * {@code FEE_SETTINGS_INVALID}. {@code reason} is stored on the row and shown in history
 * so every change is auditable.
 */
public record UpdateFeeSettingsRequest(
        @NotNull @Min(0) @Max(500)      Integer percentBps,
        @NotNull @Min(0) @Max(50_000)   Long flatFeeKobo,
        @NotNull @PositiveOrZero        Long waiveFlatBelowKobo,
        @NotNull @Min(1) @Max(500_000)  Long capFeeKobo,
        @NotBlank @Size(max = 300)      String reason
) { }
