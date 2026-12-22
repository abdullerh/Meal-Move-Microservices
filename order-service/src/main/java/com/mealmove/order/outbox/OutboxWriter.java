package com.mealmove.order.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;

/**
 * Appends one outbox row inside the caller's @Transactional method. The row commits with the
 * state change; a separate relay turns it into a Kafka message later. Callers wrap this with
 * a plain @EventListener so publishing goes through the application event bus unchanged.
 */
@Component
@RequiredArgsConstructor
public class OutboxWriter {
    private final OutboxEventRepository repository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void write(String topic, String aggregateType, String aggregateId, Object payload) {
        UUID eventId = UUID.randomUUID();
        EventEnvelope<Object> envelope = new EventEnvelope<>(
                eventId, payload.getClass().getSimpleName(), Instant.now(), aggregateId, payload);
        String json = objectMapper.writeValueAsString(envelope);
        repository.save(OutboxEvent.builder()
                .eventId(eventId)
                .aggregateType(aggregateType)
                .aggregateId(aggregateId)
                .eventType(payload.getClass().getSimpleName())
                .topic(topic)
                .payload(json)
                .build());
    }
}
