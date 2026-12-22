package com.mealmove.order.event;

import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.enums.PaymentStatus;

import java.time.Instant;
import java.util.UUID;

public record OrderStatusChangedEvent(UUID orderId, UUID customerId, UUID restaurantId,
                                      OrderStatus status, PaymentStatus paymentStatus,
                                      Instant occurredAt) {}
