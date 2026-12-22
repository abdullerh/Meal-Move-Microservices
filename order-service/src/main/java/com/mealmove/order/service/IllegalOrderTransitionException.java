package com.mealmove.order.service;

public class IllegalOrderTransitionException extends RuntimeException {
    public IllegalOrderTransitionException(String message) { super(message); }
}
