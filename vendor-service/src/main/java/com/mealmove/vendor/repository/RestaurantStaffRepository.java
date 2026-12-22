package com.mealmove.vendor.repository;

import com.mealmove.vendor.model.RestaurantStaff;
import com.mealmove.vendor.model.RestaurantStaffId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RestaurantStaffRepository extends JpaRepository<RestaurantStaff, RestaurantStaffId> {

    List<RestaurantStaff> findById_RestaurantId(UUID restaurantId);

    Optional<RestaurantStaff> findById_RestaurantIdAndId_UserId(UUID restaurantId, UUID userId);

    boolean existsById_RestaurantIdAndId_UserId(UUID restaurantId, UUID userId);

    long countById_RestaurantIdAndStaffRole(UUID restaurantId, com.mealmove.vendor.enums.StaffRole staffRole);
}
