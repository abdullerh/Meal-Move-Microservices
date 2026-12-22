package com.mealmove.order.model;

import com.mealmove.order.enums.ActorRole;
import com.mealmove.order.enums.OrderStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "order_status_history")
@Getter @NoArgsConstructor @AllArgsConstructor @Builder
public class OrderStatusHistory {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "order_id", nullable = false, updatable = false) private UUID orderId;
    @Enumerated(EnumType.STRING) @Column(name = "from_status", length = 30, updatable = false) private OrderStatus fromStatus;
    @Enumerated(EnumType.STRING) @Column(name = "to_status", nullable = false, length = 30, updatable = false) private OrderStatus toStatus;
    @Column(name = "changed_by", updatable = false) private UUID changedBy;
    @Enumerated(EnumType.STRING) @Column(name = "changed_by_role", nullable = false, length = 20, updatable = false) private ActorRole changedByRole;
    @Column(length = 500, updatable = false) private String reason;
    @CreationTimestamp @Column(name = "changed_at", nullable = false, updatable = false) private Instant changedAt;
}
