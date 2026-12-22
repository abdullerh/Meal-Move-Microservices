package com.mealmove.vendor.dto.response;

import com.mealmove.vendor.enums.StaffRole;
import com.mealmove.vendor.model.RestaurantStaff;

import java.time.Instant;
import java.util.UUID;

public record StaffResponse(UUID userId, StaffRole staffRole, UUID addedBy, Instant addedAt) {

    public static StaffResponse from(RestaurantStaff s) {
        return new StaffResponse(s.getId().getUserId(), s.getStaffRole(), s.getAddedBy(), s.getAddedAt());
    }
}
