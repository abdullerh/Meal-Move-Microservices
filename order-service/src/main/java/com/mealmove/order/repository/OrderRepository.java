package com.mealmove.order.repository;

import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.model.CustomerOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<CustomerOrder, UUID> {
    Optional<CustomerOrder> findByIdAndCustomerId(UUID id, UUID customerId);
    Optional<CustomerOrder> findByCustomerIdAndIdempotencyKey(UUID customerId, UUID idempotencyKey);
    List<CustomerOrder> findByCustomerIdOrderByCreatedAtDesc(UUID customerId);
    List<CustomerOrder> findByRestaurantIdOrderByCreatedAtDesc(UUID restaurantId);
    List<CustomerOrder> findByRestaurantIdAndStatusNotOrderByCreatedAtDesc(UUID restaurantId, OrderStatus excludedStatus);
    List<CustomerOrder> findByStatusAndCreatedAtBefore(OrderStatus status, Instant before);
}
