package com.mealmove.payment.dto;

import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;

import java.time.Instant;
import java.util.UUID;

/**
 * Safe-to-return view of a payout account. The full account number and the subaccount code
 * are never exposed to the owner UI - only the last 4 and the human-readable fields.
 * {@code holdUntil} is populated while the account is {@code PENDING_ACTIVATION} or
 * {@code PENDING_REMOVAL} so the UI can show the countdown.
 */
public record PayoutAccountResponse(UUID id, UUID restaurantId, String bankName, String bankCode,
                                    String accountName, String accountLast4,
                                    PayoutAccountStatus status, boolean primary,
                                    Instant holdUntil, Instant confirmedAt,
                                    Instant createdAt) {

    public static PayoutAccountResponse from(RestaurantPayoutAccount a) {
        return new PayoutAccountResponse(a.getId(), a.getRestaurantId(), a.getBankName(),
                a.getBankCode(), a.getAccountName(), a.getAccountLast4(),
                a.getStatus(), a.isPrimary(),
                a.getHoldUntil(), a.getConfirmedAt(), a.getCreatedAt());
    }
}
