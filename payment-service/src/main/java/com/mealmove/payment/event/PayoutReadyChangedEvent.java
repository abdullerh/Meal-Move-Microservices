package com.mealmove.payment.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted by payment-service when a restaurant gains its first ACTIVE payout account, or
 * loses its last one. Consumers (order-service, later vendor-service) use this to gate
 * order acceptance. Consumers must ignore an event with an {@code occurredAt} older than
 * the one they already have for the same restaurant - out-of-order delivery is possible.
 *
 * <p>Kafka key: {@code restaurantId.toString()} so each restaurant's events land on one
 * partition and arrive in order to a single consumer instance.
 */
public record PayoutReadyChangedEvent(UUID restaurantId, boolean ready, Instant occurredAt) {}
