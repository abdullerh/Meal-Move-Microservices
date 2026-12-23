package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * One row per restaurant, used only as a {@code SELECT … FOR UPDATE} target during the
 * submit flow. The row carries no data; it exists so two concurrent submits for the same
 * restaurant serialise on this row without taking a table-wide lock.
 */
@Entity
@Table(name = "restaurant_payout_locks")
@Getter @NoArgsConstructor
public class RestaurantPayoutLock {

    @Id
    @Column(name = "restaurant_id")
    private UUID restaurantId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
