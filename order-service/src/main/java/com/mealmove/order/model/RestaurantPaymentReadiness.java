package com.mealmove.order.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Cached mirror of payment-service's payout-ready state per restaurant. One row per
 * restaurant; the payout-ready-changed Kafka consumer upserts this row and
 * {@code createOrder} reads it as a gate.
 *
 * <p>{@code occurredAt} is the source event's clock, used to ignore out-of-order deliveries
 * that would otherwise flip a ready restaurant back to not-ready.
 */
@Entity
@Table(name = "restaurant_payment_readiness")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RestaurantPaymentReadiness {

    @Id
    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "ready", nullable = false)
    private boolean ready;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
