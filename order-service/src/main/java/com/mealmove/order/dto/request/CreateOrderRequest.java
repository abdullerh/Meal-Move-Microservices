package com.mealmove.order.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * {@code zoneCode} is required - every order must land in a known delivery zone. Customer
 * coordinates are optional (riders prefer them when available but the delivery_address is
 * the fallback); they are never logged.
 */
public record CreateOrderRequest(@NotNull UUID restaurantId,
                                 @NotNull Short zoneCode,
                                 @DecimalMin("-90")  @DecimalMax("90")  BigDecimal customerLatitude,
                                 @DecimalMin("-180") @DecimalMax("180") BigDecimal customerLongitude,
                                 @NotBlank @Size(max=500) String deliveryAddress,
                                 @Size(max=1000) String customerNote,
                                 @NotEmpty @Size(max=50) List<@Valid Item> items) {
    public record Item(@NotNull UUID menuItemId, UUID variantId,
                       @NotBlank @Size(max=150) String itemName,
                       @Min(1) @Max(99) int quantity, @NotNull @DecimalMin("0.01") BigDecimal unitPrice) {}
}
