package com.mealmove.order.controller;

import com.mealmove.order.dto.request.CreateOrderRequest;
import com.mealmove.order.dto.request.UpdateOrderStatusRequest;
import com.mealmove.order.dto.response.OrderResponse;
import com.mealmove.order.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController @RequestMapping("/api/v1/orders") @RequiredArgsConstructor
public class OrderController {
    private final OrderService service;

    @PostMapping @PreAuthorize("hasAnyRole('CUSTOMER','SUPERADMIN')") @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateOrderRequest request) {
        return service.create(UUID.fromString(jwt.getSubject()), request);
    }
    @GetMapping @PreAuthorize("hasAnyRole('CUSTOMER','SUPERADMIN')")
    public List<OrderResponse> mine(@AuthenticationPrincipal Jwt jwt) {
        return service.listCustomer(UUID.fromString(jwt.getSubject()));
    }
    @GetMapping("/{orderId}") @PreAuthorize("hasAnyRole('CUSTOMER','SUPERADMIN')")
    public OrderResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId) {
        return service.get(UUID.fromString(jwt.getSubject()), orderId);
    }
    @PostMapping("/{orderId}/cancel") @PreAuthorize("hasAnyRole('CUSTOMER','SUPERADMIN')")
    public OrderResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId) {
        return service.cancel(UUID.fromString(jwt.getSubject()), orderId);
    }
    @GetMapping("/restaurants/{restaurantId}") @PreAuthorize("hasAnyRole('VENDOR','SUPERADMIN')")
    public List<OrderResponse> restaurantOrders(@PathVariable UUID restaurantId) {
        return service.listRestaurant(restaurantId);
    }
    @PatchMapping("/{orderId}/status") @PreAuthorize("hasAnyRole('VENDOR','RIDER','SUPERADMIN')")
    public OrderResponse updateStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId, @Valid @RequestBody UpdateOrderStatusRequest request) {
        return service.updateStatus(jwt, orderId, request.status());
    }
}
