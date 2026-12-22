package com.mealmove.vendor.event;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Placeholder for publishing restaurant staff events to Kafka. */
@Slf4j
@Component
public class LoggingVendorEventPublisher implements VendorEventPublisher {

    @Override
    public void publish(RestaurantStaffAddedEvent event) {
        log.info("[event] RestaurantStaffAdded restaurantId={} userId={} role={}",
                event.restaurantId(), event.userId(), event.staffRole());
    }
}
