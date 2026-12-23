package com.mealmove.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings for the owner-SMS-confirmation + 24h-hold flow.
 */
@ConfigurationProperties(prefix = "mealmove.payout")
public record PayoutProperties(String cancelLinkBase,
                               long holdSweepInterval,
                               Duration staleAfter) {}
