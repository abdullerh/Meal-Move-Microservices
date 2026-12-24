package com.mealmove.order.service;

import com.mealmove.order.model.RestaurantPaymentReadiness;
import com.mealmove.order.repository.RestaurantPaymentReadinessRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PayoutReadyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final UUID RESTAURANT = UUID.randomUUID();

    @Mock RestaurantPaymentReadinessRepository repository;

    Clock clock;
    PayoutReadyService service;

    @BeforeEach
    void setUp() {
        clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new PayoutReadyService(repository, clock);
    }

    @Test
    void is_ready_returns_false_when_no_row_exists_so_a_restaurant_with_no_event_cannot_take_orders() {
        when(repository.findById(RESTAURANT)).thenReturn(Optional.empty());
        assertThat(service.isReady(RESTAURANT)).isFalse();
    }

    @Test
    void is_ready_returns_cached_flag() {
        when(repository.findById(RESTAURANT)).thenReturn(Optional.of(RestaurantPaymentReadiness.builder()
                .restaurantId(RESTAURANT).ready(true).occurredAt(NOW.minusSeconds(10)).updatedAt(NOW).build()));
        assertThat(service.isReady(RESTAURANT)).isTrue();

        when(repository.findById(RESTAURANT)).thenReturn(Optional.of(RestaurantPaymentReadiness.builder()
                .restaurantId(RESTAURANT).ready(false).occurredAt(NOW.minusSeconds(10)).updatedAt(NOW).build()));
        assertThat(service.isReady(RESTAURANT)).isFalse();
    }

    @Test
    void apply_update_inserts_a_row_on_the_first_event_for_a_restaurant() {
        when(repository.findById(RESTAURANT)).thenReturn(Optional.empty());
        Instant occurredAt = NOW.minusSeconds(5);
        service.applyUpdate(RESTAURANT, true, occurredAt);

        ArgumentCaptor<RestaurantPaymentReadiness> cap = ArgumentCaptor.forClass(RestaurantPaymentReadiness.class);
        verify(repository).save(cap.capture());
        RestaurantPaymentReadiness saved = cap.getValue();
        assertThat(saved.getRestaurantId()).isEqualTo(RESTAURANT);
        assertThat(saved.isReady()).isTrue();
        assertThat(saved.getOccurredAt()).isEqualTo(occurredAt);
        assertThat(saved.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void apply_update_overwrites_when_the_new_event_is_newer() {
        Instant cached = NOW.minusSeconds(60);
        Instant newer = NOW.minusSeconds(10);
        RestaurantPaymentReadiness existing = RestaurantPaymentReadiness.builder()
                .restaurantId(RESTAURANT).ready(true).occurredAt(cached).updatedAt(cached).build();
        when(repository.findById(RESTAURANT)).thenReturn(Optional.of(existing));

        service.applyUpdate(RESTAURANT, false, newer);

        verify(repository).save(existing);
        assertThat(existing.isReady()).isFalse();
        assertThat(existing.getOccurredAt()).isEqualTo(newer);
        assertThat(existing.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void apply_update_ignores_older_or_equal_events_so_an_out_of_order_delivery_cannot_flip_the_state_back() {
        Instant cached = NOW.minusSeconds(10);
        RestaurantPaymentReadiness existing = RestaurantPaymentReadiness.builder()
                .restaurantId(RESTAURANT).ready(true).occurredAt(cached).updatedAt(cached).build();
        when(repository.findById(RESTAURANT)).thenReturn(Optional.of(existing));

        // Strictly older is ignored.
        service.applyUpdate(RESTAURANT, false, NOW.minusSeconds(60));
        // Same timestamp is also ignored (isAfter is strict).
        service.applyUpdate(RESTAURANT, false, cached);

        verify(repository, never()).save(any(RestaurantPaymentReadiness.class));
        assertThat(existing.isReady()).isTrue();
        assertThat(existing.getOccurredAt()).isEqualTo(cached);
    }
}
