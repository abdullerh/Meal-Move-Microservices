package com.mealmove.order.controller;

import com.mealmove.order.client.VendorManagementClient;
import com.mealmove.order.dto.request.CreateOrderRequest;
import com.mealmove.order.dto.request.UpdateOrderStatusRequest;
import com.mealmove.order.dto.response.OrderResponse;
import com.mealmove.order.dto.response.OrderStatusHistoryResponse;
import com.mealmove.order.service.CreateOrderResult;
import com.mealmove.order.service.IdempotencyKeyRequiredException;
import com.mealmove.order.service.OrderService;
import com.mealmove.order.service.OrderValidationException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.WebUtils;
import java.util.List;
import java.util.UUID;

@RestController @RequestMapping("/api/v1/orders") @RequiredArgsConstructor
public class OrderController {
    private final OrderService service;
    private final VendorManagementClient vendorClient;

    @PostMapping @PreAuthorize("hasAnyRole('CUSTOMER','SUPERADMIN')")
    public ResponseEntity<OrderResponse> create(@AuthenticationPrincipal Jwt jwt,
                                                @RequestHeader("Idempotency-Key") UUID idempotencyKey,
                                                @Valid @RequestBody CreateOrderRequest request,
                                                HttpServletRequest http) {
        ContentCachingRequestWrapper cached = WebUtils.getNativeRequest(http, ContentCachingRequestWrapper.class);
        if (cached == null) {
            // RequestBodyCachingFilter should always wrap this endpoint; if it didn't, fail loudly.
            throw new IdempotencyKeyRequiredException("Request body not available for idempotency hashing");
        }
        CreateOrderResult result = service.create(
                UUID.fromString(jwt.getSubject()), idempotencyKey, cached.getContentAsByteArray(), request);
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
                .body(result.response());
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
    public OrderResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId,
                                @RequestParam(defaultValue = "false") boolean confirmForfeit) {
        return service.cancel(UUID.fromString(jwt.getSubject()), orderId, confirmForfeit);
    }
    @GetMapping("/restaurants/{restaurantId}") @PreAuthorize("hasAnyRole('VENDOR','SUPERADMIN')")
    public List<OrderResponse> restaurantOrders(@PathVariable UUID restaurantId) {
        return service.listRestaurant(restaurantId);
    }

    /**
     * Who accepted or rejected each order, and why. Any staff member of the restaurant can see
     * this. SUPERADMIN bypasses the membership check.
     */
    @GetMapping("/restaurants/{restaurantId}/history") @PreAuthorize("hasAnyRole('VENDOR','SUPERADMIN')")
    public List<OrderStatusHistoryResponse> restaurantHistory(@AuthenticationPrincipal Jwt jwt,
                                                              @PathVariable UUID restaurantId) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        boolean isSuperadmin = roles != null && roles.contains("SUPERADMIN");
        if (!isSuperadmin && !vendorClient.isCallerStaffAt("Bearer " + jwt.getTokenValue(), restaurantId)) {
            throw new OrderValidationException("You're not staff at this restaurant");
        }
        return service.listRestaurantHistory(restaurantId);
    }

    @PatchMapping("/{orderId}/status") @PreAuthorize("hasAnyRole('VENDOR','RIDER','SUPERADMIN')")
    public OrderResponse updateStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId,
                                      @Valid @RequestBody UpdateOrderStatusRequest request) {
        return service.updateStatus(jwt, orderId, request.status(), request.reason());
    }
}
