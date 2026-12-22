package com.mealmove.vendor.repository;

import com.mealmove.vendor.model.MenuItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MenuItemRepository extends JpaRepository<MenuItem, UUID> {

    List<MenuItem> findByRestaurantIdOrderByDisplayOrder(UUID restaurantId);

    Optional<MenuItem> findWithDetailsById(UUID id);
}
