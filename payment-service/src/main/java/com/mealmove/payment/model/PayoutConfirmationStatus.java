package com.mealmove.payment.model;

public enum PayoutConfirmationStatus {
    OPEN,       // waiting for the code (or for a resend)
    CONSUMED,   // owner typed the correct code
    EXPIRED,    // out of time or out of attempts
    REJECTED,   // 5 wrong codes - account was also rejected
    CANCELLED   // owner used "this wasn't me" before confirming
}
