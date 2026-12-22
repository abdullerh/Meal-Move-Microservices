package com.mealmove.notification.scheduled;

import com.mealmove.notification.model.NotificationDelivery;
import com.mealmove.notification.repository.NotificationDeliveryRepository;
import com.mealmove.notification.service.DeliverySender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Picks up due deliveries (status PENDING or FAILED, attempts&lt;5, nextAttemptAt&lt;=now)
 * and hands each one to {@link DeliverySender}. One row per iteration keeps a failing
 * endpoint from blocking the rest.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeliveryScheduler {

    private static final int BATCH = 50;

    private final NotificationDeliveryRepository deliveries;
    private final DeliverySender sender;

    @Scheduled(fixedDelay = 2000)
    public void drain() {
        List<NotificationDelivery> batch = deliveries.findDue(Instant.now(), PageRequest.of(0, BATCH));
        for (NotificationDelivery d : batch) {
            try {
                sender.sendOne(d);
            } catch (RuntimeException ex) {
                // DeliverySender swallows send failures itself; this catches persistence/wiring
                // problems and keeps the batch moving.
                log.error("Unexpected error draining delivery {}", d.getId(), ex);
            }
        }
    }
}
