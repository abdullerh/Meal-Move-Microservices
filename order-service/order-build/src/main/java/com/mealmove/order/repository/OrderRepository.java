package com.mealmove.order.repository;

import com.mealmove.order.model.CustomerOrder;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<CustomerOrder, UUID> {
    Optional<CustomerOrder> findByIdAndCustomerId(UUID id, UUID customerId);
    List<CustomerOrder> findByCustomerIdOrderByCreatedAtDesc(UUID customerId);
    List<CustomerOrder> findByRestaurantIdOrderByCreatedAtDesc(UUID restaurantId);
}
