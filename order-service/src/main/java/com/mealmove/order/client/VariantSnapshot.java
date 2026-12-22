package com.mealmove.order.client;

import java.math.BigDecimal;
import java.util.UUID;

public record VariantSnapshot(UUID id, String name, BigDecimal price) {}
