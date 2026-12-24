package com.mealmove.order.listener;

import com.mealmove.order.event.PayoutReadyChangedEvent;
import com.mealmove.order.outbox.EventEnvelope;
import com.mealmove.order.outbox.ProcessedEvent;
import com.mealmove.order.outbox.ProcessedEventRepository;
import com.mealmove.order.service.PayoutReadyService;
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

/**
 * Consumes payment-service's {@code payout-ready-changed} stream and keeps the local
 * {@code restaurant_payment_readiness} mirror up to date. Same envelope + processed_events
 * idempotency pattern as {@link PaymentEventListener}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayoutReadyChangedListener {

    private final PayoutReadyService payoutReadyService;
    private final ProcessedEventRepository processedEvents;
    private final ObjectMapper objectMapper;
    @Autowired @Lazy private PayoutReadyChangedListener self;

    @KafkaListener(topics = "payout-ready-changed", groupId = "order-service")
    public void onPayoutReadyChanged(String raw) {
        EventEnvelope<PayoutReadyChangedEvent> envelope;
        try {
            envelope = objectMapper.readValue(raw,
                    new TypeReference<EventEnvelope<PayoutReadyChangedEvent>>() {});
        } catch (RuntimeException ex) {
            // Match PaymentEventListener's "drop malformed with WARN"; a DLQ ships with open-item #4.
            log.warn("Dropping malformed payout-ready-changed message: {}", ex.getMessage());
            return;
        }
        try {
            self.applyOnce(envelope);
        } catch (DataIntegrityViolationException dup) {
            log.info("Duplicate payout-ready-changed event {} ignored", envelope.eventId());
        }
    }

    /** Dedupe + apply in one tx: the PK on processed_events makes a replay a rollback. */
    @Transactional
    public void applyOnce(EventEnvelope<PayoutReadyChangedEvent> envelope) {
        UUID eventId = envelope.eventId();
        if (processedEvents.existsByEventId(eventId)) {
            log.info("Payout-ready-changed event {} already processed, skipping", eventId);
            return;
        }
        processedEvents.save(ProcessedEvent.builder().eventId(eventId).build());
        PayoutReadyChangedEvent payload = envelope.payload();
        payoutReadyService.applyUpdate(
                payload.restaurantId(), payload.ready(), payload.occurredAt());
    }
}
