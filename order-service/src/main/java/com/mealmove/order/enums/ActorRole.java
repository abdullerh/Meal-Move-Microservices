package com.mealmove.order.enums;

/** Who drove a status change. SYSTEM covers payment events and the timeout scheduler. */
public enum ActorRole {
    CUSTOMER, VENDOR, SUPERADMIN, SYSTEM
}
