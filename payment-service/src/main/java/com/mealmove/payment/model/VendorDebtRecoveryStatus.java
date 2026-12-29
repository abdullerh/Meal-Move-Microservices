package com.mealmove.payment.model;

/**
 * Lifecycle of a single per-order recovery slice. Set at initialize (RESERVED) and resolved
 * by the attempt's final outcome.
 */
public enum VendorDebtRecoveryStatus {
    /** Planner wrote the row at initialize; counts against the debt's reserved_kobo. */
    RESERVED,
    /** Attempt succeeded; the recovery stands. */
    RECOVERED,
    /** Attempt abandoned / failed / initialize failed; the reserved amount returns to outstanding. */
    RELEASED,
    /** Attempt was refunded; a previously-recovered amount is added back to outstanding. */
    REVERSED;

    public boolean isTerminal() {
        return this != RESERVED;
    }
}
