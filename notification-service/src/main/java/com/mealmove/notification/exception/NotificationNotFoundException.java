package com.mealmove.notification.exception;

/**
 * Thrown either when a notification id doesn't exist, OR when it belongs to someone else.
 * Returning 404 in both cases is deliberate: a stranger probing ids must not be able to
 * tell "this id exists but isn't yours" from "this id doesn't exist".
 */
public class NotificationNotFoundException extends RuntimeException {}
