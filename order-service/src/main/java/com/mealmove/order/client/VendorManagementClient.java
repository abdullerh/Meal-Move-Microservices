package com.mealmove.order.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;

@Component
public class VendorManagementClient {

    private final RestClient restClient;

    public VendorManagementClient(@Value("${mealmove.vendor-service-url}") String baseUrl) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    public RestaurantSnapshot fetchRestaurant(UUID restaurantId) {
        return restClient.get().uri("/api/v1/restaurants/{id}", restaurantId).retrieve()
                .body(RestaurantSnapshot.class);
    }

    public List<MenuItemSnapshot> fetchMenuItems(UUID restaurantId) {
        return restClient.get().uri("/api/v1/restaurants/{id}/menu/items", restaurantId).retrieve()
                .body(new ParameterizedTypeReference<List<MenuItemSnapshot>>() {});
    }

    /** Forwards the CALLER's own token - no service-level credential needed, and it can only
     * ever reveal whether that same caller is staff, never anyone else's membership. */
    public boolean isCallerStaffAt(String bearerToken, UUID restaurantId) {
        try {
            restClient.get().uri("/api/v1/restaurants/{id}/staff/me", restaurantId)
                    .header("Authorization", bearerToken).retrieve().toBodilessEntity();
            return true;
        } catch (HttpClientErrorException.NotFound e) {
            return false;
        }
    }
}