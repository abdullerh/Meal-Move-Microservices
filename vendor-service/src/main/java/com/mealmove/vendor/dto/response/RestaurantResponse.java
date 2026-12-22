package com.mealmove.vendor.dto.response;

import com.mealmove.vendor.enums.TrustLevel;
import com.mealmove.vendor.model.Restaurant;

import java.time.Instant;
import java.util.UUID;

public record RestaurantResponse(
        UUID id, String name, String description, String address, String phone,
        boolean open, Instant pausedUntil, boolean acceptingOrders,
        UUID createdBy, TrustLevel trustLevel, Instant createdAt) {

    /**
     * acceptingOrders is what order-service and clients should gate on: open AND not currently
     * paused. trustLevel is null if the creator's VendorProfile hasn't synced yet - shown as
     * "unverified".
     */
    public static RestaurantResponse from(Restaurant r, TrustLevel trustLevel) {
        boolean accepting = r.isOpen() && (r.getPausedUntil() == null || r.getPausedUntil().isBefore(Instant.now()));
        return new RestaurantResponse(r.getId(), r.getName(), r.getDescription(), r.getAddress(),
                r.getPhone(), r.isOpen(), r.getPausedUntil(), accepting,
                r.getCreatedBy(), trustLevel, r.getCreatedAt());
    }
}
