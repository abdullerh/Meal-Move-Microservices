package com.mealmove.order.dto.request;

import jakarta.validation.constraints.DecimalMin;

import java.math.BigDecimal;

/** All fields optional; a null field means "leave this one alone". Pass an explicit null
 *  for {@code maxKm} via a separate PATCH only if you intend to make the band open-ended -
 *  the controller does not support that distinction here, so use create/delete for that. */
public record UpdateFeeBandRequest(
        @DecimalMin("0")      BigDecimal minKm,
        @DecimalMin("0.001")  BigDecimal maxKm,
        @DecimalMin("0")      BigDecimal fee) {
}
