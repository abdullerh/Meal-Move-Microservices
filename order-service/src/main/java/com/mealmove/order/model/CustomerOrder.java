package com.mealmove.order.model;

import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.enums.PaymentStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class CustomerOrder {
    @Id @GeneratedValue(strategy = GenerationType.UUID) private UUID id;
    @Column(name = "customer_id", nullable = false, updatable = false) private UUID customerId;
    @Column(name = "restaurant_id", nullable = false, updatable = false) private UUID restaurantId;
    @Column(name = "idempotency_key", nullable = false, updatable = false) private UUID idempotencyKey;
    @Column(name = "request_hash", nullable = false, updatable = false, length = 64) private String requestHash;
    @Column(name = "delivery_address", nullable = false, length = 500) private String deliveryAddress;
    @Column(name = "customer_note", length = 1000) private String customerNote;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 30) private OrderStatus status;
    @Enumerated(EnumType.STRING) @Column(name = "payment_status", nullable = false, length = 20) private PaymentStatus paymentStatus;
    @Column(name = "subtotal", nullable = false, precision = 12, scale = 2) private BigDecimal subtotal;
    @Column(name = "delivery_fee", nullable = false, precision = 12, scale = 2) private BigDecimal deliveryFee;
    @Column(name = "total", nullable = false, precision = 12, scale = 2) private BigDecimal total;

    /** Zone the delivery goes to. Nullable in the DB for historical orders that predate V9;
     *  new orders set this (OrderServiceImpl enforces it). */
    @Column(name = "zone_code", updatable = false) private Short zoneCode;
    /** Zone name snapshot - admins can rename a zone without rewriting old orders. */
    @Column(name = "zone_name", length = 200, updatable = false) private String zoneName;
    @Column(name = "distance_km", precision = 6, scale = 3, updatable = false) private BigDecimal distanceKm;
    @Column(name = "delivery_fee_discount", nullable = false, precision = 12, scale = 2) @Builder.Default private BigDecimal deliveryFeeDiscount = BigDecimal.ZERO;
    @Column(name = "service_fee", precision = 12, scale = 2) private BigDecimal serviceFee;
    @Column(name = "packaging_fee", precision = 12, scale = 2) private BigDecimal packagingFee;
    /** Captured for the rider to locate the customer. Never logged anywhere. */
    @Column(name = "customer_latitude",  precision = 9,  scale = 7, updatable = false) private BigDecimal customerLatitude;
    @Column(name = "customer_longitude", precision = 10, scale = 7, updatable = false) private BigDecimal customerLongitude;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default private List<OrderItem> items = new ArrayList<>();
    @Version private Long version;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @UpdateTimestamp @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    public void addItem(OrderItem item) { items.add(item); item.setOrder(this); }
}
