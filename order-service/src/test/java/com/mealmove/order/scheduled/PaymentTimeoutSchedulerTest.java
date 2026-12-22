package com.mealmove.order.scheduled;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mealmove.order.config.PaymentProperties;
import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.model.CustomerOrder;
import com.mealmove.order.repository.OrderRepository;
import com.mealmove.order.service.impl.OrderServiceImpl;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PaymentTimeoutSchedulerTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    @Mock OrderRepository repository;
    @Mock OrderServiceImpl orderService;

    PaymentTimeoutScheduler scheduler;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        PaymentProperties payment = new PaymentProperties(Duration.ofMinutes(20));
        scheduler = new PaymentTimeoutScheduler(repository, orderService, payment, clock);
    }

    @Test
    void cancelsOrdersOlderThanTheWindow() {
        UUID old1 = UUID.randomUUID();
        UUID old2 = UUID.randomUUID();
        when(repository.findByStatusAndCreatedAtBefore(any(), any()))
                .thenReturn(List.of(awaitingAtAge(old1, Duration.ofMinutes(25)),
                                    awaitingAtAge(old2, Duration.ofHours(1))));

        scheduler.cancelExpired();

        verify(orderService, times(1)).cancelExpired(old1);
        verify(orderService, times(1)).cancelExpired(old2);
    }

    @Test
    void queriesWithCutoffAtNowMinusTimeout() {
        when(repository.findByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of());

        scheduler.cancelExpired();

        ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(repository).findByStatusAndCreatedAtBefore(
                org.mockito.ArgumentMatchers.eq(OrderStatus.AWAITING_PAYMENT), cutoff.capture());
        // cutoff MUST be exactly now - 20min. findByStatusAndCreatedAtBefore is strict "<",
        // so an order created at exactly the cutoff instant is NOT swept this tick.
        org.assertj.core.api.Assertions.assertThat(cutoff.getValue())
                .isEqualTo(NOW.minus(Duration.ofMinutes(20)));
    }

    @Test
    void doesNothingWhenNoExpiredOrders() {
        when(repository.findByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of());

        scheduler.cancelExpired();

        verify(orderService, never()).cancelExpired(any());
    }

    private static CustomerOrder awaitingAtAge(UUID id, Duration age) {
        CustomerOrder o = CustomerOrder.builder()
                .id(id)
                .customerId(UUID.randomUUID())
                .restaurantId(UUID.randomUUID())
                .status(OrderStatus.AWAITING_PAYMENT)
                .build();
        o.setCreatedAt(NOW.minus(age));
        return o;
    }
}
