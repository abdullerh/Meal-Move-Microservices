package com.mealmove.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Request body for {@code POST /api/v1/payouts/accounts}. The owner picks a bank from
 * {@code GET /api/v1/payouts/banks} and types their own account number. Payment-service
 * resolves the account name via Paystack - the client never supplies it.
 */
public record AddPayoutAccountRequest(
        @NotBlank @Pattern(regexp = "\\d{3}", message = "Bank code must be 3 digits") String bankCode,
        @NotBlank @Pattern(regexp = "\\d{10}", message = "Account number must be 10 digits") String accountNumber,
        @NotBlank String restaurantId) {}
