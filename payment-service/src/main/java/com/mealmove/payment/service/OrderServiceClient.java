package com.mealmove.payment.service;

import com.mealmove.payment.exception.ApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.UUID;

/**
 * Forwards the caller's bearer. order-service's {@code GET /api/v1/orders/{id}} is customer-only
 * and already enforces ownership: if the token isn't the order's customer, it returns 404 and
 * that bubbles up to the caller unchanged.
 *
 * <p>All HTTP is done OUTSIDE any DB transaction - the caller must not wrap this method.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderServiceClient {

    private final RestClient orderServiceRestClient;

    public OrderView fetchOrder(UUID orderId, String bearer) {
        try {
            return orderServiceRestClient.get()
                    .uri("/api/v1/orders/{id}", orderId)
                    .header("Authorization", bearer)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (org.springframework.http.HttpRequest req,
                                                                 org.springframework.http.client.ClientHttpResponse res) -> {
                        if (res.getStatusCode().value() == 404) {
                            throw ApiException.notFound("ORDER_NOT_FOUND",
                                    "Order not found or not yours");
                        }
                        if (res.getStatusCode().value() == 401 || res.getStatusCode().value() == 403) {
                            throw ApiException.forbidden("ORDER_ACCESS_DENIED",
                                    "You cannot access this order");
                        }
                        throw ApiException.badRequest("ORDER_LOOKUP_FAILED",
                                "Order lookup rejected by order-service");
                    })
                    .body(OrderView.class);
        } catch (ResourceAccessException ex) {
            // Network-level: connect timeout, read timeout, connection refused.
            log.warn("order-service unreachable fetching {}: {}", orderId, ex.getMessage());
            throw ApiException.serviceUnavailable("ORDER_SERVICE_UNAVAILABLE",
                    "The order service is temporarily unavailable. Please try again shortly.");
        }
    }
}
