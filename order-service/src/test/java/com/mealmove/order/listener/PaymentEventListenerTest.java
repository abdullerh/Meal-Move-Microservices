package com.mealmove.order.listener;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mealmove.order.event.PaymentSucceededEvent;
import com.mealmove.order.outbox.EventEnvelope;
import com.mealmove.order.outbox.ProcessedEvent;
import com.mealmove.order.outbox.ProcessedEventRepository;
import com.mealmove.order.service.impl.OrderServiceImpl;
import java.math.BigDecimal;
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
class PaymentEventListenerTest {

    @Mock OrderServiceImpl orderService;
    @Mock ProcessedEventRepository processedEvents;

    PaymentEventListener listener;
    ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().findAndAddModules().build();
        listener = new PaymentEventListener(orderService, processedEvents, objectMapper);
        // The listener delegates to `self.applyOnce(...)` through an @Autowired @Lazy field.
        // Wire it to the instance itself so unit tests exercise the real applyOnce body.
        ReflectionTestUtils.setField(listener, "self", listener);
    }

    @Test
    void paymentSucceededOnAwaitingPaymentMovesOrderToPlaced() {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        PaymentSucceededEvent payload = new PaymentSucceededEvent(
                orderId, "ps_ref", new BigDecimal("2100"), Instant.parse("2026-12-22T10:00:00Z"));
        String raw = toJson(new EventEnvelope<>(eventId, "PaymentSucceededEvent",
                Instant.parse("2026-12-22T10:00:00Z"), orderId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(false);
        when(orderService.markPaid(orderId)).thenReturn(true);

        listener.onPaymentSucceeded(raw);

        verify(processedEvents).save(any(ProcessedEvent.class));
        verify(orderService).markPaid(orderId);
        verify(orderService, never()).requestLatePaymentRefund(any(), any());
    }

    @Test
    void duplicateEventIdIsIgnored() {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        PaymentSucceededEvent payload = new PaymentSucceededEvent(
                orderId, "ps_ref", new BigDecimal("2100"), Instant.parse("2026-12-22T10:00:00Z"));
        String raw = toJson(new EventEnvelope<>(eventId, "PaymentSucceededEvent",
                Instant.parse("2026-12-22T10:00:00Z"), orderId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(true);

        listener.onPaymentSucceeded(raw);

        verify(processedEvents, never()).save(any(ProcessedEvent.class));
        verify(orderService, never()).markPaid(any());
    }

    @Test
    void paymentForAlreadyCancelledOrderTriggersLateRefund() {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("2100");
        PaymentSucceededEvent payload = new PaymentSucceededEvent(
                orderId, "ps_ref", amount, Instant.parse("2026-12-22T10:00:00Z"));
        String raw = toJson(new EventEnvelope<>(eventId, "PaymentSucceededEvent",
                Instant.parse("2026-12-22T10:00:00Z"), orderId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(false);
        when(orderService.markPaid(orderId)).thenReturn(false); // order already cancelled

        listener.onPaymentSucceeded(raw);

        verify(orderService).markPaid(orderId);
        verify(orderService).requestLatePaymentRefund(orderId, amount);
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}
