package com.mealmove.order.outbox;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Appends one outbox row inside the caller's @Transactional method. The row commits with the
 * state change; a separate relay turns it into a Kafka message later. Callers wrap this with
 * a plain @EventListener so publishing goes through the application event bus unchanged.
 *
 * <p>The current trace context is snapshotted onto the row as a W3C {@code traceparent} so
 * the relay (running on a separate thread later) can continue the SAME trace when it sends
 * to Kafka. See {@link OutboxRelay}.
 */
@Component
@RequiredArgsConstructor
public class OutboxWriter {
    private final OutboxEventRepository repository;
    private final ObjectMapper objectMapper;
    private final Tracer tracer;
    private final Propagator propagator;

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
                .traceparent(currentTraceparent())
                .build());
    }

    /**
     * W3C traceparent for the current span, or null if there is none. Delegating to
     * {@link Propagator#inject} (rather than formatting the string ourselves) keeps the
     * sampled flag honest - the propagator sets "01" or "00" from the context's own flag.
     */
    private String currentTraceparent() {
        Span span = tracer.currentSpan();
        if (span == null) return null;
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return carrier.get("traceparent");
    }
}
