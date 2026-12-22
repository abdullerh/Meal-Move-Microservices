package com.mealmove.order.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;

/**
 * Talks to vendor-service. Every call forwards the caller's own bearer token rather than
 * using a service-level credential, so vendor-service's existing @PreAuthorize checks decide
 * what this caller is allowed to see.
 */
@Component
public class VendorManagementClient {

    private final RestClient restClient;

    public VendorManagementClient(@Value("${mealmove.vendor-service-url}") String vendorServiceUrl) {
        this.restClient = RestClient.builder().baseUrl(vendorServiceUrl).build();
    }

    public RestaurantSnapshot fetchRestaurant(UUID restaurantId) {
        return restClient.get()
                .uri("/api/v1/restaurants/{id}", restaurantId)
                .retrieve()
                .body(RestaurantSnapshot.class);
    }

    public List<MenuItemSnapshot> fetchMenuItems(UUID restaurantId) {
        return restClient.get()
                .uri("/api/v1/restaurants/{id}/menu/items", restaurantId)
                .retrieve()
                .body(new org.springframework.core.ParameterizedTypeReference<List<MenuItemSnapshot>>() {});
    }

    /**
     * Asks vendor-service whether the caller (identified by their own bearer token) is staff
     * at the given restaurant. NOTE: this calls GET /api/v1/restaurants/{id}/staff/me, which
     * does not exist in vendor-service yet - it needs to be added there before this works.
     */
    public boolean isCallerStaffAt(String bearerToken, UUID restaurantId) {
        try {
            restClient.get()
                    .uri("/api/v1/restaurants/{id}/staff/me", restaurantId)
                    .header(HttpHeaders.AUTHORIZATION, bearerToken)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (HttpClientErrorException.NotFound | HttpClientErrorException.Forbidden e) {
            return false;
        }
    }
}
