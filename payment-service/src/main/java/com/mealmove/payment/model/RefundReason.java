package com.mealmove.payment.model;

/**
 * Why a refund was created. Mapped from the order-service {@code RefundRequestedEvent.Reason}
 * for the cross-service ones, plus two internal reasons payment-service detects on its own
 * ({@code DOUBLE_CHARGE} from PAID_NEEDS_REFUND webhooks, {@code MISMATCH} from verify
 * amount/currency mismatches in {@code WebhookService}).
 *
 * <p>The reason also decides debt creation. Vendor-rejection and the two platform-fee cases
 * create a vendor_debt row; the two payment-service-internal reasons don't.
 */
public enum RefundReason {
    VENDOR_REJECTION,
    CUSTOMER_CANCEL_PLACED,
    LATE_PAYMENT,
    DOUBLE_CHARGE,
    MISMATCH;

    /** Debts flow from the first three only. */
    public boolean createsVendorDebt() {
        return this == VENDOR_REJECTION
                || this == CUSTOMER_CANCEL_PLACED
                || this == LATE_PAYMENT;
    }
}
