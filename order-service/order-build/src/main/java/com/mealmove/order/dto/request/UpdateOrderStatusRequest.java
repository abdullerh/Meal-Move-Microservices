package com.mealmove.order.dto.request;
import com.mealmove.order.enums.OrderStatus;
import jakarta.validation.constraints.NotNull;
public record UpdateOrderStatusRequest(@NotNull OrderStatus status) {}
