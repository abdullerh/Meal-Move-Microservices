package com.mealmove.order.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * Single source of "now" for the order-service. Injecting {@link Clock} anywhere that
 * needs the current instant or wall-clock time makes those sites deterministic in tests
 * and anchors them to Africa/Lagos at runtime. The system default timezone is not relied
 * on; if the JVM starts in UTC the behaviour is unchanged.
 */
@Configuration
public class ClockConfig {
    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of("Africa/Lagos"));
    }
}
