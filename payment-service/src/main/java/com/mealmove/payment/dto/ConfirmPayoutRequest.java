package com.mealmove.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** Owner's SMS confirmation payload for {@code POST /api/v1/payouts/accounts/{id}/confirm}. */
public record ConfirmPayoutRequest(
        @NotBlank @Pattern(regexp = "\\d{6}", message = "code must be 6 digits")
        String code) {}
