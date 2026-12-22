package com.mealmove.vendor.event;

public interface VendorEventPublisher {
    void publish(RestaurantStaffAddedEvent event);
}
