package com.mealmove.notification.model;

public enum DeliveryStatus {
    PENDING, SENT, FAILED;

    public boolean terminal() { return this == SENT || this == FAILED; }
}
