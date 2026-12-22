package com.mealmove.order.client;

import java.util.UUID;

/**
 * acceptingOrders is what order-service gates new orders on: it folds the vendor's manual pause
 * window into open=true, so a paused restaurant stops taking new orders without going offline.
 */
public record RestaurantSnapshot(UUID id, boolean open, boolean acceptingOrders) {}
