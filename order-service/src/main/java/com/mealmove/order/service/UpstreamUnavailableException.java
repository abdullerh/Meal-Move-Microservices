package com.mealmove.order.service;

/**
 * Thrown when vendor-service is unreachable, times out, or keeps returning 5xx after the
 * configured retries. Mapped to 503 VENDOR_SERVICE_UNAVAILABLE. Never used for 4xx responses
 * or for "not staff" / "restaurant not found" - those are deterministic answers that must
 * not look like an outage.
 */
public class UpstreamUnavailableException extends RuntimeException {
    public UpstreamUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
