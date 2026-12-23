package com.mealmove.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "mealmove.payment")
public record PaymentProperties(Duration windowClosingGrace,
                                Duration pendingReuseWindow,
                                Duration reverifyAfter,
                                long reverifySweepInterval) {}
