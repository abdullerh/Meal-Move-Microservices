package com.mealmove.order.service;

/** Thrown when a customer asks to cancel an ACCEPTED order without confirming the money is forfeited. */
public class ForfeitConfirmationRequiredException extends RuntimeException {
    public ForfeitConfirmationRequiredException(String message) {
        super(message);
    }
}
