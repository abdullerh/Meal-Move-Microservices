package com.mealmove.payment.repository;

import com.mealmove.payment.model.RestaurantPayoutLock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

/**
 * Lazy per-restaurant row used only as a SELECT … FOR UPDATE target during the submit flow.
 * {@link #ensureRow(UUID)} inserts the row on first use (idempotent) and
 * {@link #lock(UUID)} re-reads it under {@link LockModeType#PESSIMISTIC_WRITE}, so two
 * concurrent submits for the same restaurant serialise on this row - and only on this row.
 */
public interface RestaurantPayoutLockRepository extends JpaRepository<RestaurantPayoutLock, UUID> {

    @Modifying
    @Query(value = """
            INSERT INTO restaurant_payout_locks (restaurant_id)
                 VALUES (:restaurantId)
            ON CONFLICT (restaurant_id) DO NOTHING
            """, nativeQuery = true)
    void ensureRow(@Param("restaurantId") UUID restaurantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM RestaurantPayoutLock l WHERE l.restaurantId = :restaurantId")
    RestaurantPayoutLock lock(@Param("restaurantId") UUID restaurantId);
}
