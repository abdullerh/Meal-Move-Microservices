package com.mealmove.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * acceptingOrders is what order-service gates new orders on: it folds the vendor's manual pause
 * window into open=true, so a paused restaurant stops taking new orders without going offline.
 * latitude/longitude are null until the vendor sets them; without them, order creation fails
 * with RESTAURANT_LOCATION_MISSING. packagingFee is snapshotted onto each order.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RestaurantSnapshot(UUID id, boolean open, boolean acceptingOrders,
                                 BigDecimal latitude, BigDecimal longitude, BigDecimal packagingFee) {}
