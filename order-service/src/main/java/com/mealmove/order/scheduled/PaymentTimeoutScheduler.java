package com.mealmove.order.scheduled;

import com.mealmove.order.config.PaymentProperties;
import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.model.CustomerOrder;
import com.mealmove.order.repository.OrderRepository;
import com.mealmove.order.service.impl.OrderServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Cancels orders left in AWAITING_PAYMENT past the configured window. A payment that still
 * arrives for one of these is refunded by {@link com.mealmove.order.listener.PaymentEventListener};
 * the order is not revived.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentTimeoutScheduler {

    private final OrderRepository repository;
    private final OrderServiceImpl orderService;
    private final PaymentProperties paymentProperties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${mealmove.payment.sweep-interval:60000}")
    public void cancelExpired() {
        Instant cutoff = clock.instant().minus(paymentProperties.timeout());
        // Strict less-than: an order at exactly the cutoff instant survives this tick (gets swept
        // the next one). Spring Data's ...Before method compiles to created_at < :cutoff.
        List<CustomerOrder> expired = repository.findByStatusAndCreatedAtBefore(
                OrderStatus.AWAITING_PAYMENT, cutoff);
        if (expired.isEmpty()) return;
        log.info("Cancelling {} orders that timed out waiting for payment", expired.size());
        for (CustomerOrder order : expired) {
            try {
                orderService.cancelExpired(order.getId());
            } catch (RuntimeException e) {
                log.error("Failed to cancel expired order {}", order.getId(), e);
            }
        }
    }
}
