package com.mealmove.authorization.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;

@ConfigurationProperties(prefix = "mealmove.jwt")
public record JwtProperties(
        String issuer,
        Duration accessTokenTtl,
        Map<String, Duration> refreshTokenTtl,   // keyed by role name
        Resource privateKey,                      // optional; dev generates an ephemeral key
        Resource publicKey) {

    /** A user with several roles gets the SHORTEST lifetime among them (vendor+customer = 1 day). */
    public Duration refreshTtlFor(Collection<String> roleNames) {
        return roleNames.stream()
                .map(refreshTokenTtl::get)
                .filter(Objects::nonNull)
                .min(Duration::compareTo)
                .orElse(Duration.ofDays(1));
    }
}
