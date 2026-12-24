package com.mealmove.order.listener;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mealmove.order.event.PayoutReadyChangedEvent;
import com.mealmove.order.outbox.EventEnvelope;
import com.mealmove.order.outbox.ProcessedEvent;
import com.mealmove.order.outbox.ProcessedEventRepository;
import com.mealmove.order.service.PayoutReadyService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class PayoutReadyChangedListenerTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");

    @Mock PayoutReadyService payoutReadyService;
    @Mock ProcessedEventRepository processedEvents;

    PayoutReadyChangedListener listener;
    ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().findAndAddModules().build();
        listener = new PayoutReadyChangedListener(payoutReadyService, processedEvents, objectMapper);
        ReflectionTestUtils.setField(listener, "self", listener);
    }

    @Test
    void applies_a_fresh_event_once_and_writes_the_processed_marker() {
        UUID eventId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        PayoutReadyChangedEvent payload = new PayoutReadyChangedEvent(restaurantId, true, NOW);
        String raw = toJson(new EventEnvelope<>(eventId, "PayoutReadyChangedEvent",
                NOW, restaurantId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(false);

        listener.onPayoutReadyChanged(raw);

        verify(processedEvents).save(any(ProcessedEvent.class));
        verify(payoutReadyService).applyUpdate(restaurantId, true, NOW);
    }

    @Test
    void duplicate_event_id_is_skipped_without_touching_the_payout_mirror() {
        UUID eventId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        PayoutReadyChangedEvent payload = new PayoutReadyChangedEvent(restaurantId, false, NOW);
        String raw = toJson(new EventEnvelope<>(eventId, "PayoutReadyChangedEvent",
                NOW, restaurantId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(true);

        listener.onPayoutReadyChanged(raw);

        verify(payoutReadyService, never()).applyUpdate(any(), anyBoolean(), any());
        verify(processedEvents, never()).save(any(ProcessedEvent.class));
    }

    @Test
    void malformed_message_is_dropped_with_a_warn_and_does_not_crash_the_consumer() {
        // "not json at all" fails Jackson parsing; the listener must swallow it so Kafka
        // doesn't redeliver forever. Open-item #4 adds a DLQ before launch.
        listener.onPayoutReadyChanged("not json at all");

        verify(processedEvents, never()).existsByEventId(any());
        verify(payoutReadyService, never()).applyUpdate(any(), anyBoolean(), any());
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}
