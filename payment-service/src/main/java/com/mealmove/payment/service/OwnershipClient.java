package com.mealmove.payment.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.mealmove.payment.exception.ApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.UUID;

/**
 * Asks vendor-service "what role does this caller have at this restaurant?". Forwards the
 * caller's own bearer, so no service credentials are involved. Runs OUTSIDE any transaction -
 * callers must not wrap this method in a {@code @Transactional}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OwnershipClient {

    private final RestClient vendorServiceRestClient;

    /** Throws 403 {@code NOT_OWNER} if the caller isn't the restaurant's OWNER. */
    public void requireOwner(UUID restaurantId, String bearer) {
        String role = lookupRole(restaurantId, bearer);
        if (role == null) {
            throw ApiException.forbidden("NOT_OWNER", "You are not staff of this restaurant");
        }
        if (!"OWNER".equals(role)) {
            throw ApiException.forbidden("NOT_OWNER",
                    "Only the restaurant OWNER can manage payout accounts");
        }
    }

    private String lookupRole(UUID restaurantId, String bearer) {
        try {
            StaffRoleResponse body = vendorServiceRestClient.get()
                    .uri("/api/v1/restaurants/{id}/staff/me/role", restaurantId)
                    .header("Authorization", bearer)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                        if (res.getStatusCode().value() == 404) {
                            // Not on staff; caller is treated as having no role for this id.
                            // We signal that by returning null from onStatus not throwing here -
                            // but RestClient needs us to throw; so we throw a sentinel instead.
                            throw new NotStaffSignal();
                        }
                        if (res.getStatusCode().value() == 401 || res.getStatusCode().value() == 403) {
                            throw ApiException.forbidden("OWNER_LOOKUP_DENIED",
                                    "Could not verify your access to this restaurant");
                        }
                        throw ApiException.badRequest("OWNER_LOOKUP_FAILED",
                                "Unexpected response verifying ownership");
                    })
                    .body(StaffRoleResponse.class);
            return body == null ? null : body.role();
        } catch (NotStaffSignal signal) {
            return null;
        } catch (ResourceAccessException ex) {
            log.warn("vendor-service unreachable on ownership check for {}: {}",
                    restaurantId, ex.getMessage());
            throw ApiException.serviceUnavailable("VENDOR_SERVICE_UNAVAILABLE",
                    "The vendor service is temporarily unavailable. Please try again shortly.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StaffRoleResponse(String role) {}

    /** Internal signal that the 404 path fell through. */
    private static final class NotStaffSignal extends RuntimeException {
        private NotStaffSignal() { super(null, null, false, false); }
    }
}
