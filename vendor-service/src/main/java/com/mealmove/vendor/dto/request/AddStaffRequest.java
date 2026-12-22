package com.mealmove.vendor.dto.request;

import com.mealmove.vendor.enums.StaffRole;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record AddStaffRequest(
        @NotNull UUID userId,
        @NotNull StaffRole staffRole) {   // MANAGER or STAFF only - OWNER is set only at creation
}
