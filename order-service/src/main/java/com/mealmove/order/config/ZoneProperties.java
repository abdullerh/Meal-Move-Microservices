package com.mealmove.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;

/**
 * Zone matching and clock settings. maxMatchDistanceM is the haversine radius (metres)
 * inside which a customer counts as "in" the nearest zone; beyond it the API returns
 * OUTSIDE_DELIVERY_AREA. timezone controls how opens_at and closes_at (wall-clock
 * TIME values stored in the zones table) are compared to "now" for the openNow flag.
 */
@ConfigurationProperties(prefix = "mealmove.zones")
public record ZoneProperties(int maxMatchDistanceM, ZoneId timezone) {
    public ZoneProperties {
        if (maxMatchDistanceM <= 0) {
            maxMatchDistanceM = 700;
        }
        if (timezone == null) {
            timezone = ZoneId.of("Africa/Lagos");
        }
    }
}
