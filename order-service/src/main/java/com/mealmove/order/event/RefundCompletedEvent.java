package com.mealmove.order.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Inbound from payment-service when a refund has been fully processed. */
public record RefundCompletedEvent(UUID orderId, String refundReference, BigDecimal amount, Instant refundedAt) {}
