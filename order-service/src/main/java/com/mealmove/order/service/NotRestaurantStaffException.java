package com.mealmove.order.service;

/**
 * Raised when a VENDOR caller tries to act on an order for a restaurant they are not staff at.
 * Mapped to 403 NOT_RESTAURANT_STAFF so a vendor UI can tell "you are not permitted here" apart
 * from the generic "something about the order is invalid" 409.
 */
public class NotRestaurantStaffException extends RuntimeException {
    public NotRestaurantStaffException(String message) { super(message); }
}
