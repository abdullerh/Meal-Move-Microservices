package com.mealmove.authorization.outbox;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.header.Header;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Pulls outbox rows the business tx committed and pushes them to Kafka, in insertion order.
 * Each row carries a W3C {@code traceparent} snapshotted when it was written; we restore
 * that context so {@link KafkaTemplate}'s observation writes a single {@code traceparent}
 * header whose traceId matches the originating request.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {
    private static final int BATCH_SIZE = 100;
    private static final long KAFKA_SEND_TIMEOUT_SECONDS = 5;

    /**
     * Event types whose payload carries a one-time code. After a successful send the row
     * is deleted instead of stamped with {@code published_at}, so the code never sits in
     * the audit trail waiting for the 7-day cleanup. Payment-service will add its own
     * code-carrying types (e.g. payout-change-requested) to this set when it ships.
     */
    private static final Set<String> CODE_CARRYING_EVENTS = Set.of("VerificationCodeRequestedEvent");

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final Tracer tracer;
    private final Propagator propagator;

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void publishBatch() {
        List<OutboxEvent> batch = repository.findUnpublished(PageRequest.of(0, BATCH_SIZE));
        for (OutboxEvent event : batch) {
            try {
                SendResult<String, String> result = sendInRestoredTrace(event);
                logOutgoingHeadersIfDebug(event, result);
                if (CODE_CARRYING_EVENTS.contains(event.getEventType())) {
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

    private static void logOutgoingHeadersIfDebug(OutboxEvent event, SendResult<String, String> result) {
        if (!log.isDebugEnabled()) return;
        long tpCount = 0;
        String seen = null;
        for (Header h : result.getProducerRecord().headers()) {
            if ("traceparent".equals(h.key())) {
                tpCount++;
                seen = new String(h.value(), StandardCharsets.UTF_8);
            }
        }
        log.debug("Outbox event {} sent on topic {}: traceparent-headers={} value='{}' stored='{}'",
                event.getEventId(), event.getTopic(), tpCount, seen, event.getTraceparent());
    }

    private static String truncate(String s) {
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }
}
