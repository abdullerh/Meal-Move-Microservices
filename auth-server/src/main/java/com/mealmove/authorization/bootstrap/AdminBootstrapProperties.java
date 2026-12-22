package com.mealmove.authorization.bootstrap;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "mealmove.admin-bootstrap")
public record AdminBootstrapProperties(
        boolean enabled,
        String email,
        String password,
        String phone,
        String fullName
) {}