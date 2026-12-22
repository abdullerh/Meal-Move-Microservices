package com.mealmove.order.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Order-service asks payment-service to refund a customer. feeBearer decides who absorbs the
 * Paystack processing fee: VENDOR when the vendor rejects a paid order, CUSTOMER when a payment
 * arrives after the order timed out, PLATFORM when the customer cancels a PLACED order.
 */
public record RefundRequestedEvent(UUID orderId, BigDecimal amount, String reason,
                                   FeeBearer feeBearer, Instant requestedAt) {
    public enum Reason { VENDOR_REJECTED, LATE_PAYMENT, CUSTOMER_CANCELLED_PLACED }
    public enum FeeBearer { VENDOR, CUSTOMER, PLATFORM }
}
