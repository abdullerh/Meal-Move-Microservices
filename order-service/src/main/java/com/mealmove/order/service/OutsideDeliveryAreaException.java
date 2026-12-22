package com.mealmove.order.service;

public class OutsideDeliveryAreaException extends RuntimeException {
    public OutsideDeliveryAreaException(String message) {
        super(message);
    }
}
