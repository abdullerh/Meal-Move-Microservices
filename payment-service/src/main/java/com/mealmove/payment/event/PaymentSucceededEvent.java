package com.mealmove.payment.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Outbound to order-service. Shape matches order-service's record exactly:
 * {@code (orderId, paystackReference, amount /* NAIRA *&#47;, paidAt)}. The naira amount is
 * converted from the attempt's {@code amount_kobo} at publish time.
 */
public record PaymentSucceededEvent(UUID orderId, String paystackReference, BigDecimal amount, Instant paidAt) {}
