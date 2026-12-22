package com.mealmove.order.dto.request;
import com.mealmove.order.enums.OrderStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** reason is required when status == REJECTED; the service enforces that. */
public record UpdateOrderStatusRequest(@NotNull OrderStatus status, @Size(max = 500) String reason) {}
