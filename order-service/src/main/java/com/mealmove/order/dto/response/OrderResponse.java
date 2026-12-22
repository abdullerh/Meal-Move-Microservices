package com.mealmove.order.dto.response;

import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.enums.PaymentStatus;
import com.mealmove.order.model.CustomerOrder;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Fees are broken out so the UI can show each line separately. The arithmetic is
 * {@code total = foodSubtotal + packagingFee + deliveryFee + serviceFee - deliveryFeeDiscount}.
 * Historical orders (created before V9) have null zone/fee fields and only {@code total} and
 * {@code deliveryFee} are guaranteed.
 */
public record OrderResponse(UUID id, UUID customerId, UUID restaurantId,
                            Short zoneCode, String zoneName,
                            String deliveryAddress, String customerNote,
                            OrderStatus status, PaymentStatus paymentStatus,
                            BigDecimal foodSubtotal, BigDecimal packagingFee,
                            BigDecimal deliveryFee, BigDecimal deliveryFeeDiscount,
                            BigDecimal serviceFee, BigDecimal total,
                            List<Item> items,
                            Instant paymentExpiresAt, Instant createdAt, Instant updatedAt) {
    /**
     * {@code unitPrice} is the per-unit price including any add-on deltas; {@code lineTotal}
     * is {@code unitPrice * quantity}. {@code variantId} / {@code variantName} are null for
     * items without variants and for historical orders that predate V10.
     */
    public record Item(UUID menuItemId, String itemName, int quantity,
                       UUID variantId, String variantName,
                       BigDecimal unitPrice, BigDecimal lineTotal,
                       List<Addon> addons) {
        public record Addon(UUID addonId, String name, BigDecimal price) {}
    }

    /**
     * paymentExpiresAt is createdAt + the server-side timeout. The frontend only displays
     * the countdown; the server enforces the limit through PaymentTimeoutScheduler.
     */
    public static OrderResponse from(CustomerOrder order, Duration paymentTimeout) {
        Instant expiresAt = order.getCreatedAt() == null ? null : order.getCreatedAt().plus(paymentTimeout);
        return new OrderResponse(order.getId(), order.getCustomerId(), order.getRestaurantId(),
                order.getZoneCode(), order.getZoneName(),
                order.getDeliveryAddress(), order.getCustomerNote(), order.getStatus(), order.getPaymentStatus(),
                order.getSubtotal(), order.getPackagingFee(),
                order.getDeliveryFee(), order.getDeliveryFeeDiscount(),
                order.getServiceFee(), order.getTotal(),
                order.getItems().stream()
                        .map(i -> new Item(i.getMenuItemId(), i.getItemName(), i.getQuantity(),
                                i.getVariantId(), i.getVariantName(),
                                i.getUnitPrice(), i.getLineTotal(),
                                i.getAddons().stream()
                                        .map(a -> new Item.Addon(a.getAddonId(), a.getName(), a.getPrice()))
                                        .toList())).toList(),
                expiresAt, order.getCreatedAt(), order.getUpdatedAt());
    }
}
