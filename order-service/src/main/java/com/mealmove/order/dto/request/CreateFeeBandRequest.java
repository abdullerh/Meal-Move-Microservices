package com.mealmove.order.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/** {@code maxKm} may be null to create the open-ended tail band. */
public record CreateFeeBandRequest(
        @NotNull @DecimalMin("0")      BigDecimal minKm,
                 @DecimalMin("0.001")  BigDecimal maxKm,
        @NotNull @DecimalMin("0")      BigDecimal fee) {
}
