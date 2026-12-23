package com.mealmove.payment.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Outbound to order-service. Shape matches order-service's record exactly.
 * A verification-mismatch success does NOT publish this event (see WebhookService javadoc).
 */
public record PaymentFailedEvent(UUID orderId, String reason, Instant failedAt) {}
