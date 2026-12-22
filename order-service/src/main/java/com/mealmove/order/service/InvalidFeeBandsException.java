package com.mealmove.order.service;

/**
 * The current mutation would leave the fee_bands table in an invalid shape: a gap between
 * bands, an overlap, no open-ended tail band, more than one open-ended band, or the first
 * band not starting at 0 km. Mapped to 409 INVALID_FEE_BANDS; the transaction rolls back so
 * nothing persists.
 */
public class InvalidFeeBandsException extends RuntimeException {
    public InvalidFeeBandsException(String message) {
        super(message);
    }
}
