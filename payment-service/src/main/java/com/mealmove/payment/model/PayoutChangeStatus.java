package com.mealmove.payment.model;

/** Admin-review request lifecycle. */
public enum PayoutChangeStatus {
    OPEN,
    APPROVED,
    REJECTED,
    EXPIRED,
    CONSUMED
}
