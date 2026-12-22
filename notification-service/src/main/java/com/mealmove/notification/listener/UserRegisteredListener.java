package com.mealmove.notification.listener;

import com.mealmove.notification.event.EventEnvelope;
import com.mealmove.notification.event.UserRegisteredEvent;
import com.mealmove.notification.inbox.ProcessedEvent;
import com.mealmove.notification.inbox.ProcessedEventRepository;
import com.mealmove.notification.model.UserContact;
import com.mealmove.notification.repository.UserContactRepository;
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
 * Fills the contact directory. Every arriving row supersedes the stored one on the same
 * {@code userId} (last write wins), so an admin backfill with a fresh eventId updates
 * stale contact details.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserRegisteredListener {

    private static final TypeReference<EventEnvelope<UserRegisteredEvent>> TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final UserContactRepository contacts;
    private final ProcessedEventRepository processedEvents;
    @Autowired @Lazy private UserRegisteredListener self;

    @KafkaListener(topics = "user-registered", groupId = "notification-service")
    public void onUserRegistered(String raw) {
        EventEnvelope<UserRegisteredEvent> envelope;
        try {
            envelope = objectMapper.readValue(raw, TYPE);
        } catch (StreamReadException | DatabindException ex) {
            log.warn("Malformed user-registered envelope dropped: {}", ex.getMessage());
            return;
        }
        UserRegisteredEvent event = envelope.payload();
        if (event == null || event.userId() == null) {
            log.warn("user-registered envelope {} had no usable payload - dropping", envelope.eventId());
            return;
        }
        try {
            self.applyOnce(envelope.eventId(), event);
        } catch (DataIntegrityViolationException dup) {
            log.info("Duplicate user-registered event {} ignored", envelope.eventId());
        }
    }

    @Transactional
    public void applyOnce(UUID eventId, UserRegisteredEvent event) {
        if (processedEvents.existsByEventId(eventId)) {
            log.info("user-registered event {} already processed, skipping", eventId);
            return;
        }
        processedEvents.save(ProcessedEvent.builder().eventId(eventId).build());

        UserContact contact = contacts.findById(event.userId())
                .orElseGet(() -> UserContact.builder().userId(event.userId()).build());
        contact.setFullName(event.fullName());
        contact.setEmail(event.email());
        contact.setPhone(event.phone());
        contacts.save(contact);

        log.info("Synced contact for userId={} (event {})", event.userId(), eventId);
    }
}
