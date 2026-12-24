package com.mealmove.notification.model;

/**
 * {@code OK}: the notification rendered and its deliveries were created.
 * {@code FAILED_TEMPLATE}: rendering left unfilled {placeholder}s, so the row was saved as a
 * tombstone and no deliveries were created. A separate NOTIFICATION_TEMPLATE_FAILED alert
 * goes to SUPERADMIN in-app.
 */
public enum NotificationStatus {
    OK,
    FAILED_TEMPLATE
}
