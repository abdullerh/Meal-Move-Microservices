package com.mealmove.vendor.security;

import com.mealmove.vendor.enums.StaffRole;
import com.mealmove.vendor.repository.RestaurantStaffRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Backs @PreAuthorize checks like @restaurantAccess.isStaff(#restaurantId, authentication). */
@Component("restaurantAccess")
@RequiredArgsConstructor
public class RestaurantAccess {

    private final RestaurantStaffRepository staffRepository;

    public boolean isStaff(UUID restaurantId, Authentication authentication) {
        if (hasSuperadmin(authentication)) {
            return true;
        }
        return currentUserId(authentication)
                .map(userId -> staffRepository.existsById_RestaurantIdAndId_UserId(restaurantId, userId))
                .orElse(false);
    }

    public boolean isOwner(UUID restaurantId, Authentication authentication) {
        if (hasSuperadmin(authentication)) {
            return true;
        }
        return currentUserId(authentication)
                .flatMap(userId -> staffRepository.findById_RestaurantIdAndId_UserId(restaurantId, userId))
                .map(staff -> staff.getStaffRole() == StaffRole.OWNER)
                .orElse(false);
    }

    private java.util.Optional<UUID> currentUserId(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken token) {
            return java.util.Optional.of(UUID.fromString(token.getToken().getSubject()));
        }
        return java.util.Optional.empty();
    }
    private boolean hasSuperadmin(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_SUPERADMIN"));
    }
}
