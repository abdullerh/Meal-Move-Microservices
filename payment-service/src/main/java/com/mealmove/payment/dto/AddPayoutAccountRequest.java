package com.mealmove.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/v1/payouts/accounts}. The owner picks a bank from
 * {@code GET /api/v1/payouts/banks} and types their own account number. Payment-service
 * resolves the account name via Paystack - the client never supplies it.
 * <p>
 * {@code mismatchReason} is validated at the service layer: it must be present (≤500 chars)
 * if and only if the Paystack-resolved name doesn't match the owner's full_name JWT claim.
 * {@code replacesAccountId} marks an explicit replacement: the sibling account it names must
 * belong to the same restaurant and be {@code ACTIVE}.
 */
public record AddPayoutAccountRequest(
        @NotBlank @Pattern(regexp = "\\d{3}", message = "Bank code must be 3 digits") String bankCode,
        @NotBlank @Pattern(regexp = "\\d{10}", message = "Account number must be 10 digits") String accountNumber,
        @NotBlank String restaurantId,
        @Size(max = 500) String mismatchReason,
        String replacesAccountId) {}
