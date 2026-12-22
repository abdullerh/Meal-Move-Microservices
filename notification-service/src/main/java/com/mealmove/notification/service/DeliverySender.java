package com.mealmove.notification.service;

import com.mealmove.notification.model.Channel;
import com.mealmove.notification.model.DeliveryStatus;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationDelivery;
import com.mealmove.notification.model.UserContact;
import com.mealmove.notification.repository.NotificationDeliveryRepository;
import com.mealmove.notification.repository.NotificationRepository;
import com.mealmove.notification.repository.UserContactRepository;
import com.mealmove.notification.send.EmailSender;
import com.mealmove.notification.send.SmsSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Pushes one PENDING/FAILED delivery to its channel, updates its status, and - once every
 * delivery for the parent notification is terminal - redacts the parent body if the
 * template was code-carrying.
 *
 * <p>Separated from the scheduler so each delivery runs in its own small transaction;
 * one send failing doesn't stall the batch.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeliverySender {

    public static final int MAX_ATTEMPTS = 5;

    private final NotificationRepository notifications;
    private final NotificationDeliveryRepository deliveries;
    private final UserContactRepository contacts;
    private final EmailSender emailSender;
    private final SmsSender smsSender;

    @Transactional
    public void sendOne(NotificationDelivery delivery) {
        Notification n = notifications.findById(delivery.getNotificationId())
                .orElseThrow(() -> new IllegalStateException("Delivery " + delivery.getId() + " has no notification"));

        // Look up the contact at send time (not at request time), so a notification-requested
        // that arrived before this user's user-registered just requeues instead of hard-failing.
        String destination = destinationFor(delivery, n.getUserId());
        if (destination == null) {
            // Not a send failure - a missing directory entry. Reschedule WITHOUT burning an
            // attempt; the max-5 cap is reserved for real send errors.
            delivery.setStatus(DeliveryStatus.PENDING);
            delivery.setLastError("contact not yet synced");
            delivery.setNextAttemptAt(Instant.now().plus(Duration.ofSeconds(30)));
            deliveries.save(delivery);
            log.info("Requeued delivery {} (userId={}, channel={}) - waiting for directory sync",
                    delivery.getId(), n.getUserId(), delivery.getChannel());
            return;
        }
        delivery.setDestination(destination);

        try {
            if (delivery.getChannel() == Channel.EMAIL) {
                emailSender.send(destination, n.getSubject(), n.getBody());
            } else if (delivery.getChannel() == Channel.SMS) {
                smsSender.send(destination, n.getBody());
            } else {
                // IN_APP rows are inserted as SENT; the scheduler's query never picks them up.
                throw new IllegalStateException("Scheduler picked up a non-remote channel: " + delivery.getChannel());
            }
            delivery.setStatus(DeliveryStatus.SENT);
            delivery.setSentAt(Instant.now());
            delivery.setLastError(null);
            deliveries.save(delivery);
            log.info("Sent delivery {} (userId={}, channel={}, template={})",
                    delivery.getId(), n.getUserId(), delivery.getChannel(), n.getTemplate());
            maybeRedact(n);
        } catch (RuntimeException ex) {
            int next = delivery.getAttempts() + 1;
            delivery.setAttempts(next);
            // Keep the error class/message, not the stack - we don't want PII in the stack
            // string to end up persisted here.
            delivery.setLastError(ex.getClass().getSimpleName() + ": " + truncate(ex.getMessage()));
            delivery.setStatus(DeliveryStatus.FAILED);
            delivery.setNextAttemptAt(Instant.now().plus(backoffFor(next)));
            deliveries.save(delivery);
            log.warn("Delivery {} failed (attempt {}/{}, userId={}, channel={}): {}",
                    delivery.getId(), next, MAX_ATTEMPTS, n.getUserId(), delivery.getChannel(),
                    ex.getClass().getSimpleName());
            // Only check redact once no retries remain; otherwise the body is still needed.
            if (next >= MAX_ATTEMPTS) maybeRedact(n);
        }
    }

    private String destinationFor(NotificationDelivery delivery, java.util.UUID userId) {
        // Listeners pass the destination in when they already have it (OTPs carry one).
        if (delivery.getDestination() != null && !delivery.getDestination().isBlank()) {
            return delivery.getDestination();
        }
        Optional<UserContact> contact = contacts.findById(userId);
        if (contact.isEmpty()) return null;
        UserContact c = contact.get();
        return switch (delivery.getChannel()) {
            case EMAIL -> c.getEmail();
            case SMS -> c.getPhone();
            case IN_APP -> null;
        };
    }

    /**
     * Once every delivery for a code-carrying notification is terminal, replace the body
     * so a later DB dump or support screen never shows the code. Called inside the same tx
     * as the final status flip so the two commit together.
     */
    private void maybeRedact(Notification n) {
        if (!n.isCodeCarrying() || n.isRedacted()) return;
        if (!deliveries.allTerminalForNotification(n.getId())) return;
        n.setSubject(TemplateRenderer.REDACTED_SUBJECT);
        n.setBody(TemplateRenderer.REDACTED_BODY);
        n.setRedacted(true);
        notifications.save(n);
        log.info("Redacted body of notification {} (template={})", n.getId(), n.getTemplate());
    }

    private static Duration backoffFor(int attempt) {
        // 30s, 1m, 2m, 4m, 8m - capped by MAX_ATTEMPTS check at the call site.
        long seconds = 30L * (1L << Math.min(attempt - 1, 4));
        return Duration.ofSeconds(seconds);
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}
