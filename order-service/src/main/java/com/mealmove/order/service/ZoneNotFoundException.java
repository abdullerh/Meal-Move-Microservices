package com.mealmove.order.service;

public class ZoneNotFoundException extends RuntimeException {
    public ZoneNotFoundException(short code) {
        super("Zone " + code + " not found");
    }
}
