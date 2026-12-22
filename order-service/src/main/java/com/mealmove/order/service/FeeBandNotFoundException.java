package com.mealmove.order.service;

public class FeeBandNotFoundException extends RuntimeException {
    public FeeBandNotFoundException(short id) {
        super("Fee band " + id + " not found");
    }
}
