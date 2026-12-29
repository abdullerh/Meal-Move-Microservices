package com.mealmove.payment.model;

/**
 * Lifecycle of a vendor-debt row:
 * <ul>
 *   <li>{@link #AWAITING_REFUND} - debt recorded at refund-requested time; recovery is
 *       paused until the refund actually completes.</li>
 *   <li>{@link #OPEN} - refund succeeded; the planner may now recover slices on later orders.</li>
 *   <li>{@link #CLOSED} - every kobo has been recovered.</li>
 *   <li>{@link #CANCELLED} - the refund ended FAILED, so Meal Move never paid the customer
 *       and the debt should not be collected.</li>
 * </ul>
 */
public enum VendorDebtStatus {
    AWAITING_REFUND,
    OPEN,
    CLOSED,
    CANCELLED;

    public boolean isTerminal() {
        return this == CLOSED || this == CANCELLED;
    }

    /** True while the debt still affects what later orders recover. */
    public boolean isLive() {
        return this == AWAITING_REFUND || this == OPEN;
    }
}
