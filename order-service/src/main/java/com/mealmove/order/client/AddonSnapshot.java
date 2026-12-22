package com.mealmove.order.client;

import java.math.BigDecimal;
import java.util.UUID;

/** Snapshot of one selectable add-on as returned by vendor-service's menu endpoint. */
public record AddonSnapshot(UUID id, String name, BigDecimal priceDelta, boolean available) {}
