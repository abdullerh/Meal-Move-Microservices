package com.mealmove.payment.model;

/** Why admin review is open. The kind dictates what approve does. */
public enum PayoutChangeKind {
    NAME_MISMATCH,
    REPLACEMENT,
    REMOVAL
}
