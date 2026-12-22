package com.mealmove.order.event;

import com.mealmove.order.model.CustomerOrder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaOrderEventPublisher implements OrderEventPublisher {
    private final KafkaTemplate<String, OrderStatusChangedEvent> kafkaTemplate;

    @Override
    public void publishStatusChanged(CustomerOrder order) {
        OrderStatusChangedEvent event = new OrderStatusChangedEvent(order.getId(), order.getCustomerId(),
                order.getRestaurantId(), order.getStatus(), Instant.now());
        kafkaTemplate.send("order-status-changed", order.getId().toString(), event)
                .whenComplete((result, error) -> {
                    if (error != null) log.error("Failed to publish order status event for order {}", order.getId(), error);
                });
    }
}
