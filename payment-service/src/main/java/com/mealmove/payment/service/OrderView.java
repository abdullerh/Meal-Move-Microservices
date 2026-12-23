package com.mealmove.payment.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Narrow view of order-service's {@code OrderResponse} - only the fields initialize needs.
 * {@link JsonIgnoreProperties}({@code ignoreUnknown = true}) protects us if order-service
 * ever adds a field.
 *
 * <p>{@code restaurantId} and the three money components are needed from Part 2 on for the
 * split calculator: Meal Move takes delivery fee - discount + service fee + half the
 * estimated Paystack fee + outstanding vendor debts; the rest goes to the vendor.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderView(UUID id, UUID customerId, UUID restaurantId,
                        String status, String paymentStatus,
                        BigDecimal deliveryFee, BigDecimal deliveryFeeDiscount,
                        BigDecimal serviceFee, BigDecimal total,
                        Instant paymentExpiresAt) {}
