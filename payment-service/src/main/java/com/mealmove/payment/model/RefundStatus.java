package com.mealmove.payment.model;

/**
 * Lifecycle of a Part 3 refund row.
 * <ul>
 *   <li>{@code REFUND_PENDING} - call to Paystack is queued (first try or 5xx/I/O retry).</li>
 *   <li>{@code REFUND_PROCESSING} - Paystack accepted the refund; waiting on refund.processed webhook.</li>
 *   <li>{@code REFUNDED} - terminal success.</li>
 *   <li>{@code FAILED} - terminal failure: a 4xx we can't recover from, 5 retries exhausted, or refund.failed from Paystack.</li>
 *   <li>{@code ON_HOLD} - payment-service won't call Paystack. Used for verification mismatches; admin + finance must act.</li>
 * </ul>
 */
public enum RefundStatus {
    REFUND_PENDING,
    REFUND_PROCESSING,
    REFUNDED,
    FAILED,
    ON_HOLD;

    public boolean isTerminal() {
        return this == REFUNDED || this == FAILED;
    }
}
