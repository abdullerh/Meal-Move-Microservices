package com.mealmove.payment.model;

/**
 * Lifecycle of a restaurant payout account:
 * <ul>
 *   <li>{@code ACTIVE} - name matched at submission (or admin approved later). Eligible for split.</li>
 *   <li>{@code PENDING_ADMIN_REVIEW} - Paystack returned a different name, or this is a replacement.
 *       The Paystack subaccount already exists but is NEVER used on initialize until approved.</li>
 *   <li>{@code REJECTED} - admin rejected; the Paystack subaccount has been deactivated.</li>
 *   <li>{@code REPLACED} - superseded by a later approved account; kept for history.</li>
 *   <li>{@code REMOVED} - owner removed with admin approval; kept for history.</li>
 * </ul>
 */
public enum PayoutAccountStatus {
    ACTIVE,
    PENDING_ADMIN_REVIEW,
    REJECTED,
    REPLACED,
    REMOVED
}
