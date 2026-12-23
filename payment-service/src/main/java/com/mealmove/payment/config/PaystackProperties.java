package com.mealmove.payment.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code secretKey} is marked {@link NotBlank} so the application fails fast on startup
 * when {@code PAYSTACK_SECRET_KEY} isn't set. Never log this value.
 */
@Validated
@ConfigurationProperties(prefix = "mealmove.paystack")
public record PaystackProperties(@NotBlank String baseUrl,
                                 @NotBlank String secretKey,
                                 Duration connectTimeout,
                                 Duration readTimeout) {}
