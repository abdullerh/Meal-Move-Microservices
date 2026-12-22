package com.mealmove.order.repository;

import com.mealmove.order.model.OrderStatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface OrderStatusHistoryRepository extends JpaRepository<OrderStatusHistory, Long> {
    List<OrderStatusHistory> findByOrderIdOrderByChangedAtAsc(UUID orderId);

    /** Every history row for every order at this restaurant, newest first. */
    @Query("""
            SELECT h FROM OrderStatusHistory h
            WHERE h.orderId IN (SELECT o.id FROM CustomerOrder o WHERE o.restaurantId = :restaurantId)
            ORDER BY h.changedAt DESC
            """)
    List<OrderStatusHistory> findByRestaurantId(UUID restaurantId);
}
