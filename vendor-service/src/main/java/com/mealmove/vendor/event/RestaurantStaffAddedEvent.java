package com.mealmove.vendor.event;

import com.mealmove.vendor.enums.StaffRole;

import java.time.Instant;
import java.util.UUID;

/** Published when an owner adds staff, so Auth can grant VENDOR without review (per our design). */
public record RestaurantStaffAddedEvent(UUID restaurantId, UUID userId, StaffRole staffRole,
                                        UUID addedBy, Instant occurredAt) {
}
