package com.mealmove.order.service;

import com.mealmove.order.model.RestaurantPaymentReadiness;
import com.mealmove.order.repository.RestaurantPaymentReadinessRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Mirror of payment-service's payout-ready state. {@link #isReady(UUID) isReady} is called
 * from {@code createOrder}; {@link #applyUpdate applyUpdate} is called from the
 * {@code payout-ready-changed} Kafka consumer.
 *
 * <p>A restaurant with no cached row counts as not ready. Events older than the cached
 * {@code occurredAt} are ignored (Kafka can re-deliver out of order after a rebalance).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayoutReadyService {

    private final RestaurantPaymentReadinessRepository repository;
    private final Clock clock;

    @Transactional(readOnly = true)
    public boolean isReady(UUID restaurantId) {
        return repository.findById(restaurantId)
                .map(RestaurantPaymentReadiness::isReady)
                .orElse(false);
    }

    @Transactional
    public void applyUpdate(UUID restaurantId, boolean ready, Instant occurredAt) {
        Instant now = clock.instant();
        RestaurantPaymentReadiness row = repository.findById(restaurantId).orElse(null);
        if (row == null) {
            row = RestaurantPaymentReadiness.builder()
                    .restaurantId(restaurantId)
                    .ready(ready)
                    .occurredAt(occurredAt)
                    .updatedAt(now)
                    .build();
            repository.save(row);
            return;
        }
        if (!occurredAt.isAfter(row.getOccurredAt())) {
            log.info("Ignoring stale payout-ready-changed for restaurant {}: event occurredAt {} "
                    + "is not newer than cached {}", restaurantId, occurredAt, row.getOccurredAt());
            return;
        }
        row.setReady(ready);
        row.setOccurredAt(occurredAt);
        row.setUpdatedAt(now);
        repository.save(row);
    }
}
