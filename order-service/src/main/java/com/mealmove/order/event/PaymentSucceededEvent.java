package com.mealmove.order.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Inbound from payment-service when Paystack confirms funds have cleared. */
public record PaymentSucceededEvent(UUID orderId, String paystackReference, BigDecimal amount, Instant paidAt) {}
