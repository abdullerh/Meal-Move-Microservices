package com.mealmove.vendor.service;

import com.mealmove.vendor.event.VendorEventPublisher;
import com.mealmove.vendor.repository.RestaurantRepository;
import com.mealmove.vendor.repository.RestaurantStaffRepository;
import com.mealmove.vendor.repository.VendorProfileRepository;
import com.mealmove.vendor.service.impl.RestaurantServiceImpl;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RestaurantServiceImplTest {
    private final RestaurantRepository restaurants = mock(RestaurantRepository.class);
    private final RestaurantStaffRepository staff = mock(RestaurantStaffRepository.class);
    private final VendorProfileRepository vendorProfiles = mock(VendorProfileRepository.class);
    private final VendorEventPublisher events = mock(VendorEventPublisher.class);
    private final RestaurantServiceImpl service =
            new RestaurantServiceImpl(restaurants, staff, vendorProfiles, events);
    private final UUID restaurantId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @Test
    void isStaffReturnsTrueWhenMembershipExists() {
        when(staff.existsById_RestaurantIdAndId_UserId(restaurantId, userId)).thenReturn(true);
        assertTrue(service.isStaff(restaurantId, userId));
    }

    @Test
    void isStaffReturnsFalseWhenNoMembership() {
        when(staff.existsById_RestaurantIdAndId_UserId(restaurantId, userId)).thenReturn(false);
        assertFalse(service.isStaff(restaurantId, userId));
        // Reads only - no side effects on other collaborators.
        verifyNoInteractions(restaurants, vendorProfiles, events);
    }
}