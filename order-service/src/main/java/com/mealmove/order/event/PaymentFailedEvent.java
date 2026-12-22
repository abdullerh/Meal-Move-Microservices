package com.mealmove.order.event;

import java.time.Instant;
import java.util.UUID;

/** Inbound from payment-service when Paystack rejects or abandons the charge. */
public record PaymentFailedEvent(UUID orderId, String reason, Instant failedAt) {}
