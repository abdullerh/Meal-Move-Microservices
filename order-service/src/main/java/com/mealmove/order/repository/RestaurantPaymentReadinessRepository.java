package com.mealmove.order.repository;

import com.mealmove.order.model.RestaurantPaymentReadiness;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface RestaurantPaymentReadinessRepository
        extends JpaRepository<RestaurantPaymentReadiness, UUID> {
}
