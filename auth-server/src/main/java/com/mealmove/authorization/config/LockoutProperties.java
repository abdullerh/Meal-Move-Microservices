package com.mealmove.authorization.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "mealmove.lockout")
public record LockoutProperties(int maxFailedAttempts, Duration duration) {
}
