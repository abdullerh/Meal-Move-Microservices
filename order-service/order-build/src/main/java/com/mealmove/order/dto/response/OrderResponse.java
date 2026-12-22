package com.mealmove.order.dto.response;

import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.model.CustomerOrder;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(UUID id, UUID customerId, UUID restaurantId, String deliveryAddress,
                            String customerNote, OrderStatus status, BigDecimal subtotal,
                            BigDecimal deliveryFee, BigDecimal total, List<Item> items,
                            Instant createdAt, Instant updatedAt) {
    public record Item(UUID menuItemId, String itemName, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {}
    public static OrderResponse from(CustomerOrder order) {
        return new OrderResponse(order.getId(), order.getCustomerId(), order.getRestaurantId(),
                order.getDeliveryAddress(), order.getCustomerNote(), order.getStatus(), order.getSubtotal(),
                order.getDeliveryFee(), order.getTotal(), order.getItems().stream()
                .map(i -> new Item(i.getMenuItemId(), i.getItemName(), i.getQuantity(), i.getUnitPrice(), i.getLineTotal())).toList(),
                order.getCreatedAt(), order.getUpdatedAt());
    }
}
