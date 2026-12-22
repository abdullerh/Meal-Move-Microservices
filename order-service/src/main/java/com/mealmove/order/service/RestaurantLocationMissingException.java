package com.mealmove.order.service;

public class RestaurantLocationMissingException extends RuntimeException {
    public RestaurantLocationMissingException(String message) {
        super(message);
    }
}
