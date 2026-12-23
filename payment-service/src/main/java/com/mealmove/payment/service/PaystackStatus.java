package com.mealmove.payment.service;

/**
 * Normalised view of Paystack's {@code /transaction/verify} {@code status} field.
 *
 * <p>Paystack's string is not the attempt's final fate while the checkout session is still
 * live. In particular, {@code "abandoned"} during a 20-minute window means "the user hasn't
 * completed yet", not "the user won't pay"; treating it as terminal is how a premature
 * FAILED happened in the first real end-to-end test.
 */
public enum PaystackStatus {
    /** Money moved to our Paystack balance. Always re-verify amount + currency before applying. */
    SUCCESS,
    /** Genuine terminal failure at Paystack ({@code failed} or {@code reversed}). */
    FAILED,
    /** Paystack couldn't locate this reference. Treated as ABANDONED only by Phase B. */
    NOT_FOUND,
    /** Session not complete yet ({@code abandoned}, {@code ongoing}, {@code pending}, {@code processing}, {@code queued}, or anything we don't recognise). */
    NON_TERMINAL;

    public static PaystackStatus of(String raw) {
        if (raw == null) return NON_TERMINAL;
        return switch (raw.trim().toLowerCase()) {
            case "success"               -> SUCCESS;
            case "failed", "reversed"    -> FAILED;
            case "abandoned", "ongoing",
                 "pending", "processing",
                 "queued"                -> NON_TERMINAL;
            default                      -> NON_TERMINAL;
        };
    }
}
