package com.mealmove.order.dto.response;

import com.mealmove.order.enums.ActorRole;
import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.model.OrderStatusHistory;

import java.time.Instant;
import java.util.UUID;

public record OrderStatusHistoryResponse(UUID orderId, OrderStatus fromStatus, OrderStatus toStatus,
                                         UUID changedBy, ActorRole changedByRole, String reason,
                                         Instant changedAt) {
    public static OrderStatusHistoryResponse from(OrderStatusHistory h) {
        return new OrderStatusHistoryResponse(h.getOrderId(), h.getFromStatus(), h.getToStatus(),
                h.getChangedBy(), h.getChangedByRole(), h.getReason(), h.getChangedAt());
    }
}
