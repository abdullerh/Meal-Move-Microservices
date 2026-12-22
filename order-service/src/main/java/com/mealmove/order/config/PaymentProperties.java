package com.mealmove.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "mealmove.payment")
public record PaymentProperties(Duration timeout) {}
