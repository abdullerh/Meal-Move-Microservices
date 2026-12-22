package com.mealmove.order.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record CreateOrderRequest(@NotNull UUID restaurantId,
                                 @NotBlank @Size(max=500) String deliveryAddress,
                                 @Size(max=1000) String customerNote,
                                 @NotEmpty @Size(max=50) List<@Valid Item> items) {
    public record Item(@NotNull UUID menuItemId, UUID variantId,
                       @NotBlank @Size(max=150) String itemName,
                       @Min(1) @Max(99) int quantity, @NotNull @DecimalMin("0.01") BigDecimal unitPrice) {}
}
