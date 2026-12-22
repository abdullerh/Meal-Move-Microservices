package com.mealmove.order.service;

import com.mealmove.order.dto.response.OrderResponse;

/** Tells the controller whether this create returned a fresh order or an idempotent replay. */
public record CreateOrderResult(OrderResponse response, boolean replayed) {}
