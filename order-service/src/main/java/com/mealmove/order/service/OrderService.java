package com.mealmove.order.service;

import com.mealmove.order.dto.request.CreateOrderRequest;
import com.mealmove.order.dto.response.OrderResponse;
import com.mealmove.order.dto.response.OrderStatusHistoryResponse;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.UUID;

public interface OrderService {
    CreateOrderResult create(UUID customerId, UUID idempotencyKey, byte[] rawBody, CreateOrderRequest request);
    OrderResponse get(UUID customerId, UUID orderId);
    List<OrderResponse> listCustomer(UUID customerId);
    List<OrderResponse> listRestaurant(UUID restaurantId);
    OrderResponse cancel(UUID customerId, UUID orderId, boolean confirmForfeit);
    OrderResponse updateStatus(Jwt jwt, UUID orderId, com.mealmove.order.enums.OrderStatus status, String reason);
    List<OrderStatusHistoryResponse> listRestaurantHistory(UUID restaurantId);
}
