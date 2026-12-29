package com.mealmove.payment.model;

/**
 * Owner-chosen acceleration of a debt's recovery schedule. {@link #HALF} pulls 50%
 * of outstanding on the next order, {@link #FULL} pulls 100%. "Slower than the default"
 * is deliberately not offered - the owner can only speed recovery up.
 */
public enum VendorDebtSpeedup {
    HALF,
    FULL
}
