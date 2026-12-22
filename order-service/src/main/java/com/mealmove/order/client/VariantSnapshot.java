package com.mealmove.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One size option as served by vendor-service. {@code available} lets staff hide a variant
 * ("Large sold out") without rewriting the menu; pre-V5 restaurants always return true.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VariantSnapshot(UUID id, String name, BigDecimal price, boolean available) {}
