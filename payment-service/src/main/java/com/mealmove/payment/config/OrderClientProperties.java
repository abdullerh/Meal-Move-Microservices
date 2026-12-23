package com.mealmove.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "mealmove.order-client")
public record OrderClientProperties(Duration connectTimeout, Duration readTimeout) {}
