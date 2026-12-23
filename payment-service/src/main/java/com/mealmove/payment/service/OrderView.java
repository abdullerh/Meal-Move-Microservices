package com.mealmove.payment.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Narrow view of order-service's {@code OrderResponse} - only the fields initialize needs.
 * {@link JsonIgnoreProperties}({@code ignoreUnknown = true}) protects us if order-service
 * ever adds a field.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderView(UUID id, UUID customerId, String status, String paymentStatus,
                        BigDecimal total, Instant paymentExpiresAt) {}
