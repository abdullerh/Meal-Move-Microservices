package com.mealmove.payment.model;

/**
 * Lifecycle of a restaurant payout account.
 * <ul>
 *   <li>{@link #PENDING_OWNER_CONFIRMATION} – row created, waiting for the 6-digit SMS code.</li>
 *   <li>{@link #PENDING_ADMIN_REVIEW} – owner confirmed, but the name mismatched; admin must decide.</li>
 *   <li>{@link #PENDING_ACTIVATION} – confirmed (and admin-approved if mismatch); 24-hour hold.</li>
 *   <li>{@link #ACTIVE} – usable in splits.</li>
 *   <li>{@link #PENDING_REMOVAL} – owner confirmed removal; 24-hour hold before it goes.</li>
 *   <li>{@link #REMOVED} – terminal; soft delete.</li>
 *   <li>{@link #REJECTED} – 5 wrong codes, confirmation expired, admin rejected, or stale.</li>
 *   <li>{@link #CANCELLED} – owner used "this wasn't me" during the hold.</li>
 *   <li>{@link #REPLACED} – a replacement finished its hold and took this one's slot.</li>
 * </ul>
 */
public enum PayoutAccountStatus {
    PENDING_OWNER_CONFIRMATION,
    PENDING_ADMIN_REVIEW,
    PENDING_ACTIVATION,
    ACTIVE,
    PENDING_REMOVAL,
    REMOVED,
    REJECTED,
    CANCELLED,
    REPLACED
}
