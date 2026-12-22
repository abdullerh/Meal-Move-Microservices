package com.mealmove.order.event;

import com.mealmove.order.outbox.OutboxWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Translates in-process domain events to outbox rows. The @EventListener runs synchronously in
 * the publisher's thread while its @Transactional is still open, so the outbox INSERT commits
 * (or rolls back) with the business write. The relay publishes to Kafka afterwards.
 */
@Component
@RequiredArgsConstructor
public class KafkaOrderEventPublisher {
    private final OutboxWriter outbox;

    @EventListener
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        outbox.write("order-status-changed", "Order", event.orderId().toString(), event);
    }

    @EventListener
    public void onRefundRequested(RefundRequestedEvent event) {
        outbox.write("refund-requested", "Order", event.orderId().toString(), event);
    }
}
