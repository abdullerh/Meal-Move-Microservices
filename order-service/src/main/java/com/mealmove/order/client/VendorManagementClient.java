package com.mealmove.order.client;

import com.mealmove.order.service.OrderValidationException;
import com.mealmove.order.service.UpstreamUnavailableException;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Synchronous HTTP client for vendor-service. Every call goes through a {@link RetryTemplate}
 * that retries once on 5xx and connection/timeout errors; 4xx responses are deliberately
 * excluded from retry because they are deterministic answers.
 *
 * <h2>Error mapping</h2>
 * <ul>
 *   <li>Vendor 404 on a restaurant fetch -> {@link OrderValidationException}
 *       ("This restaurant doesn't exist"), surfacing as 409 ORDER_VALIDATION_FAILED.</li>
 *   <li>5xx, I/O errors or timeouts after the retry -> {@link UpstreamUnavailableException},
 *       surfacing as 503 VENDOR_SERVICE_UNAVAILABLE. Vendor-service being down must never
 *       look like "not staff" or "restaurant not found".</li>
 *   <li>{@code /staff/me}: 404 or 403 -> {@code false} (not staff). 5xx / I/O / timeout
 *       -> {@link UpstreamUnavailableException}.</li>
 * </ul>
 */
@Component
public class VendorManagementClient {

    private final RestClient restClient;
    private final RetryTemplate retryTemplate;

    public VendorManagementClient(RestClient vendorRestClient, RetryTemplate vendorRetryTemplate) {
        this.restClient = vendorRestClient;
        this.retryTemplate = vendorRetryTemplate;
    }

    public RestaurantSnapshot fetchRestaurant(UUID restaurantId) {
        return withRetry(() -> {
            try {
                return restClient.get().uri("/api/v1/restaurants/{id}", restaurantId).retrieve()
                        .body(RestaurantSnapshot.class);
            } catch (HttpClientErrorException.NotFound e) {
                throw new OrderValidationException("This restaurant doesn't exist");
            }
        });
    }

    public List<MenuItemSnapshot> fetchMenuItems(UUID restaurantId) {
        return withRetry(() -> {
            try {
                return restClient.get().uri("/api/v1/restaurants/{id}/menu/items", restaurantId).retrieve()
                        .body(new ParameterizedTypeReference<List<MenuItemSnapshot>>() {});
            } catch (HttpClientErrorException.NotFound e) {
                throw new OrderValidationException("This restaurant doesn't exist");
            }
        });
    }

    /**
     * Forwards the CALLER's own token - no service-level credential needed, and it can only
     * ever reveal whether that same caller is staff, never anyone else's membership. 404 and
     * 403 both read as "not staff"; a 5xx or outage read that way would silently lock vendors
     * out of their own orders, so those propagate as UpstreamUnavailableException.
     */
    public boolean isCallerStaffAt(String bearerToken, UUID restaurantId) {
        return withRetry(() -> {
            try {
                restClient.get().uri("/api/v1/restaurants/{id}/staff/me", restaurantId)
                        .header("Authorization", bearerToken).retrieve().toBodilessEntity();
                return true;
            } catch (HttpClientErrorException.NotFound | HttpClientErrorException.Forbidden e) {
                return false;
            }
        });
    }

    /**
     * Runs {@code call} inside the retry template and translates a surviving 5xx or
     * connection failure into {@link UpstreamUnavailableException}. A READ timeout
     * is split out at the inner catch so it fails fast without retry - the upstream
     * already received the request and retrying only burns the gateway's budget.
     *
     * <p>Framework 7's {@link RetryTemplate#invoke(Supplier)} unwraps the internal
     * {@code RetryException} wrapper before rethrowing the underlying cause, so we can
     * catch the real types here.
     */
    private <T> T withRetry(Supplier<T> call) {
        Supplier<T> wrapped = () -> {
            try {
                return call.get();
            } catch (ResourceAccessException e) {
                if (isConnectFailure(e)) {
                    throw e; // let the retry policy fire once
                }
                // read timeout or other mid-stream I/O error - fail immediately
                throw new UpstreamUnavailableException("vendor-service read timeout: " + e.getMessage(), e);
            }
        };
        try {
            return retryTemplate.invoke(wrapped);
        } catch (HttpServerErrorException | ResourceAccessException e) {
            throw new UpstreamUnavailableException("vendor-service unreachable: " + e.getMessage(), e);
        }
    }

    /**
     * {@link ResourceAccessException} wraps the JDK HttpClient's I/O exceptions. We only
     * want to retry when the TCP connect itself failed; a read-side timeout is final.
     */
    private static boolean isConnectFailure(ResourceAccessException e) {
        Throwable cause = e.getCause();
        return cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException;
    }
}
