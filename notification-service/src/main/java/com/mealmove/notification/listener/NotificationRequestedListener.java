package com.mealmove.notification.listener;

import com.mealmove.notification.event.EventEnvelope;
import com.mealmove.notification.event.NotificationRequestedEvent;
import com.mealmove.notification.inbox.ProcessedEvent;
import com.mealmove.notification.inbox.ProcessedEventRepository;
import com.mealmove.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/**
 * Generic fan-out endpoint over Kafka: any service can ask us to notify a user on one or
 * more channels by publishing a {@link NotificationRequestedEvent}. Destination is resolved
 * from the directory at SEND time, so a request that beats user-registered just requeues.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRequestedListener {

    private static final TypeReference<EventEnvelope<NotificationRequestedEvent>> TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;
    private final ProcessedEventRepository processedEvents;
    @Autowired @Lazy private NotificationRequestedListener self;

    @KafkaListener(topics = "notification-requested", groupId = "notification-service")
    public void onNotificationRequested(String raw) {
        EventEnvelope<NotificationRequestedEvent> envelope;
        try {
            envelope = objectMapper.readValue(raw, TYPE);
        } catch (StreamReadException | DatabindException ex) {
            log.warn("Malformed notification-requested envelope dropped: {}", ex.getMessage());
            return;
        }
        NotificationRequestedEvent event = envelope.payload();
        if (event == null || event.template() == null
                || event.channels() == null || event.channels().isEmpty()) {
            log.warn("notification-requested envelope {} had an unusable payload - dropping",
                    envelope.eventId());
            return;
        }
        boolean hasUserId = event.userId() != null;
        boolean hasAudience = event.audienceRoles() != null && !event.audienceRoles().isEmpty();
        if (hasUserId == hasAudience) {
            // Exactly one of userId / audienceRoles must be set. Both-or-neither is a
            // malformed request; dropping is preferable to picking a silent default.
            log.warn("notification-requested envelope {} has {} userId AND audienceRoles - dropping",
                    envelope.eventId(), hasUserId ? "both" : "neither");
            return;
        }
        try {
            self.applyOnce(envelope.eventId(), event);
        } catch (DataIntegrityViolationException dup) {
            log.info("Duplicate notification-requested event {} ignored", envelope.eventId());
        }
    }

    @Transactional
    public void applyOnce(UUID eventId, NotificationRequestedEvent event) {
        if (processedEvents.existsByEventId(eventId)) {
            log.info("notification-requested event {} already processed, skipping", eventId);
            return;
        }
        processedEvents.save(ProcessedEvent.builder().eventId(eventId).build());

        if (event.userId() != null) {
            log.info("Handled notification-requested: eventId={} userId={} template={} channels={}",
                    eventId, event.userId(), event.template(), event.channels());
            notificationService.create(event.userId(), event.template(), event.params(),
                    event.channels(), null);
        } else {
            log.info("Handled notification-requested: eventId={} audienceRoles={} template={} channels={}",
                    eventId, event.audienceRoles(), event.template(), event.channels());
            notificationService.createForAudience(event.audienceRoles(), event.template(),
                    event.params(), event.channels());
        }
    }
}
