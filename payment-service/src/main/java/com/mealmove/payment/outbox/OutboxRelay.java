package com.mealmove.payment.outbox;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Pulls outbox rows the business tx committed and pushes them to Kafka in insertion order.
 * Each row carries a W3C {@code traceparent} snapshotted when it was written; we restore
 * that context so {@link KafkaTemplate}'s observation writes a single matching
 * {@code traceparent} header.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {
    private static final int BATCH_SIZE = 100;
    private static final long KAFKA_SEND_TIMEOUT_SECONDS = 5;

    /**
     * Notification templates whose payload carries a one-time 6-digit code. After a
     * successful send the outbox row is deleted instead of stamped with {@code published_at},
     * so the raw code never sits in the audit trail waiting for the 7-day cleanup. Must stay
     * in sync with notification-service's {@code TemplateRenderer.CODE_CARRYING_TEMPLATES}.
     */
    static final Set<String> CODE_CARRYING_TEMPLATES = Set.of("OTP_CODE", "PAYOUT_CHANGE_REQUESTED");

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final Tracer tracer;
    private final Propagator propagator;
    private final ObjectMapper objectMapper;

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void publishBatch() {
        List<OutboxEvent> batch = repository.findUnpublished(PageRequest.of(0, BATCH_SIZE));
        for (OutboxEvent event : batch) {
            try {
                sendInRestoredTrace(event);
                if (isCodeCarrying(event)) {
                    repository.delete(event);
                } else {
                    event.setPublishedAt(Instant.now());
                    event.setLastError(null);
                }
            } catch (Exception ex) {
                event.setAttempts(event.getAttempts() + 1);
                event.setLastError(truncate(ex.toString()));
                log.error("Outbox publish failed for event {} (topic {}, attempt {}) - stopping batch",
                        event.getEventId(), event.getTopic(), event.getAttempts(), ex);
                return;
            }
        }
    }

    /**
     * True iff this event is a {@code notification-requested} envelope whose inner
     * {@code payload.template} is in {@link #CODE_CARRYING_TEMPLATES}. A parse failure is
     * treated as "not code-carrying" so a buggy envelope doesn't silently lose its audit row.
     */
    boolean isCodeCarrying(OutboxEvent event) {
        if (!"notification-requested".equals(event.getTopic())) return false;
        try {
            JsonNode root = objectMapper.readTree(event.getPayload());
            JsonNode tpl = root.path("payload").path("template");
            return tpl.isString() && CODE_CARRYING_TEMPLATES.contains(tpl.asString());
        } catch (Exception ex) {
            log.warn("Could not inspect outbox event {} for code-carrying template: {}",
                    event.getEventId(), ex.getMessage());
            return false;
        }
    }

    private SendResult<String, String> sendInRestoredTrace(OutboxEvent event)
            throws java.util.concurrent.ExecutionException, InterruptedException, java.util.concurrent.TimeoutException {
        String traceparent = event.getTraceparent();
        if (traceparent == null) {
            return kafkaTemplate.send(event.getTopic(), event.getAggregateId(), event.getPayload())
                    .get(KAFKA_SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
        Span parent = propagator.extract(Map.of("traceparent", traceparent), Map::get).start();
        try (Tracer.SpanInScope scope = tracer.withSpan(parent)) {
            return kafkaTemplate.send(event.getTopic(), event.getAggregateId(), event.getPayload())
                    .get(KAFKA_SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
            parent.end();
        }
    }

    private static String truncate(String s) {
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }
}
