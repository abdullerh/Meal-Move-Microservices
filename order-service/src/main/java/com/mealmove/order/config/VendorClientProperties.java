package com.mealmove.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Timeouts for the vendor-service RestClient. Sized against the gateway's 6s order-route
 * budget: see {@link VendorClientConfig} for the worst-case math. Defaults:
 * {@code connect = 1s}, {@code read = 2s}; overridable with
 * {@code mealmove.vendor-client.connect-timeout} and {@code mealmove.vendor-client.read-timeout}.
 */
@ConfigurationProperties(prefix = "mealmove.vendor-client")
public record VendorClientProperties(Duration connectTimeout, Duration readTimeout) {
    public VendorClientProperties {
        if (connectTimeout == null) connectTimeout = Duration.ofSeconds(1);
        if (readTimeout == null)    readTimeout    = Duration.ofSeconds(2);
    }
}
