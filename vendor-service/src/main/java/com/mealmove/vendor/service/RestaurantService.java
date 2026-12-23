package com.mealmove.vendor.service;

import com.mealmove.vendor.dto.request.AddStaffRequest;
import com.mealmove.vendor.dto.request.CreateRestaurantRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantLocationRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantPackagingFeeRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantRequest;
import com.mealmove.vendor.dto.response.RestaurantResponse;
import com.mealmove.vendor.dto.response.StaffResponse;

import java.util.List;
import java.util.UUID;

public interface RestaurantService {

    RestaurantResponse create(UUID ownerId, CreateRestaurantRequest request);

    RestaurantResponse get(UUID restaurantId);

    RestaurantResponse update(UUID restaurantId, UpdateRestaurantRequest request);

    RestaurantResponse setLocation(UUID restaurantId, UpdateRestaurantLocationRequest request);

    RestaurantResponse setPackagingFee(UUID restaurantId, UpdateRestaurantPackagingFeeRequest request);

    RestaurantResponse setOpen(UUID restaurantId, boolean open);

    RestaurantResponse pause(UUID restaurantId, int minutes);

    RestaurantResponse resume(UUID restaurantId);

    List<StaffResponse> listStaff(UUID restaurantId);

    StaffResponse addStaff(UUID restaurantId, UUID actorId, AddStaffRequest request);

    boolean isStaff(UUID restaurantId, UUID userId);

    /** Returns the caller's staff role at a restaurant, or empty if they're not on staff. */
    java.util.Optional<com.mealmove.vendor.enums.StaffRole> staffRoleOf(UUID restaurantId, UUID userId);

    void removeStaff(UUID restaurantId, UUID actorId, UUID targetUserId);
}
