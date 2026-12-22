package com.mealmove.order.listener;

import com.mealmove.order.event.PaymentFailedEvent;
import com.mealmove.order.event.PaymentSucceededEvent;
import com.mealmove.order.event.RefundCompletedEvent;
import com.mealmove.order.outbox.EventEnvelope;
import com.mealmove.order.outbox.ProcessedEvent;
import com.mealmove.order.outbox.ProcessedEventRepository;
import com.mealmove.order.service.impl.OrderServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Receives payment-service's decisions and drives the matching state changes. Each handler
 * records the event's id in processed_events in the same transaction as the state change, so
 * a duplicate delivery (which the outbox can produce after a mid-ack crash) is a no-op.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentEventListener {

    private final OrderServiceImpl orderService;
    private final ProcessedEventRepository processedEvents;
    private final ObjectMapper objectMapper;
    /** Self-reference so applyOnce() goes through the proxy and its @Transactional actually applies. */
    @Autowired @Lazy private PaymentEventListener self;

    @KafkaListener(topics = "payment-succeeded", groupId = "order-service")
    public void onPaymentSucceeded(String raw) {
        handle(raw, new TypeReference<EventEnvelope<PaymentSucceededEvent>>() {}, env -> {
            PaymentSucceededEvent event = env.payload();
            boolean applied = orderService.markPaid(event.orderId());
            if (!applied) {
                log.warn("payment-succeeded arrived for order {} that was no longer AWAITING_PAYMENT " +
                        "(likely timed-out) - requesting late-payment refund", event.orderId());
                orderService.requestLatePaymentRefund(event.orderId(), event.amount());
            }
        });
    }

    @KafkaListener(topics = "payment-failed", groupId = "order-service")
    public void onPaymentFailed(String raw) {
        handle(raw, new TypeReference<EventEnvelope<PaymentFailedEvent>>() {},
                env -> orderService.markPaymentFailed(env.payload().orderId()));
    }

    @KafkaListener(topics = "refund-completed", groupId = "order-service")
    public void onRefundCompleted(String raw) {
        handle(raw, new TypeReference<EventEnvelope<RefundCompletedEvent>>() {},
                env -> orderService.markRefunded(env.payload().orderId()));
    }

    private <T> void handle(String raw, TypeReference<EventEnvelope<T>> type, Consumer<EventEnvelope<T>> action) {
        EventEnvelope<T> envelope = objectMapper.readValue(raw, type);
        try {
            self.applyOnce(envelope.eventId(), () -> action.accept(envelope));
        } catch (DataIntegrityViolationException dup) {
            log.info("Duplicate event {} ignored", envelope.eventId());
        }
    }

    /** Dedupe + action in one tx: the PK on processed_events makes a replay a rollback. */
    @Transactional
    public void applyOnce(UUID eventId, Runnable action) {
        if (processedEvents.existsByEventId(eventId)) {
            log.info("Event {} already processed, skipping", eventId);
            return;
        }
        processedEvents.save(ProcessedEvent.builder().eventId(eventId).build());
        action.run();
    }
}
