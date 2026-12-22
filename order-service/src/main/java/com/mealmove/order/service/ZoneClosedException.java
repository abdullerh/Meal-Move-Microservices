package com.mealmove.order.service;

public class ZoneClosedException extends RuntimeException {
    public ZoneClosedException(String message) {
        super(message);
    }
}
