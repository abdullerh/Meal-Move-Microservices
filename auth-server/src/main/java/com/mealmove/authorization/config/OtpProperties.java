// ===== config/OtpProperties.java =====
package com.mealmove.authorization.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "mealmove.otp")
public record OtpProperties(
        Duration ttl,
        int maxAttempts,
        int maxSendsPerHour,
        String secret,
        boolean logCodes) {
}