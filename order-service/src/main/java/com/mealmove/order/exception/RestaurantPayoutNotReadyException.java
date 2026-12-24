package com.mealmove.order.exception;

/**
 * Thrown by {@code OrderServiceImpl.persistNew} when the restaurant has no ACTIVE primary
 * payout account (either no cached row or {@code ready=false} in the mirror). Mapped to
 * 409 {@code RESTAURANT_PAYOUT_NOT_READY} by {@code GlobalExceptionHandler}.
 */
public class RestaurantPayoutNotReadyException extends RuntimeException {
    public RestaurantPayoutNotReadyException(String message) {
        super(message);
    }
}
