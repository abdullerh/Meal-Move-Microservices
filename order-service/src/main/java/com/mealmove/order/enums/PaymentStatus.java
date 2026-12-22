package com.mealmove.order.enums;

/**
 * Order-service's local view of payment state. Payment-service owns the source of truth and
 * sends payment-succeeded / payment-failed / refund-completed events to drive these transitions.
 * FORFEITED is set locally when a customer cancels after the vendor has accepted - the vendor
 * keeps the money and no refund is issued.
 */
public enum PaymentStatus {
    UNPAID, PAID, FAILED, REFUND_PENDING, REFUNDED, FORFEITED
}
