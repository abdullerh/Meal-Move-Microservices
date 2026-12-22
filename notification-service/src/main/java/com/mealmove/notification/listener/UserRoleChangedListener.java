package com.mealmove.notification.listener;

import com.mealmove.notification.event.EventEnvelope;
import com.mealmove.notification.event.UserRoleChangedEvent;
import com.mealmove.notification.inbox.ProcessedEvent;
import com.mealmove.notification.inbox.ProcessedEventRepository;
import com.mealmove.notification.inbox.UserRole;
import com.mealmove.notification.inbox.UserRoleRepository;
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
 * Keeps user_roles in sync with auth-server. GRANTED upserts; REVOKED deletes. Processed
 * via the standard envelope-dedupe pattern, so a replay (e.g. the admin backfill) is a
 * no-op on this side.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserRoleChangedListener {

    private static final TypeReference<EventEnvelope<UserRoleChangedEvent>> TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final UserRoleRepository userRoles;
    private final ProcessedEventRepository processedEvents;
    @Autowired @Lazy private UserRoleChangedListener self;

    @KafkaListener(topics = "user-role-changed", groupId = "notification-service")
    public void onUserRoleChanged(String raw) {
        EventEnvelope<UserRoleChangedEvent> envelope;
        try {
            envelope = objectMapper.readValue(raw, TYPE);
        } catch (StreamReadException | DatabindException ex) {
            log.warn("Malformed user-role-changed envelope dropped: {}", ex.getMessage());
            return;
        }
        UserRoleChangedEvent event = envelope.payload();
        if (event == null || event.userId() == null || event.roleName() == null || event.action() == null) {
            log.warn("user-role-changed envelope {} had an unusable payload - dropping", envelope.eventId());
            return;
        }
        try {
            self.applyOnce(envelope.eventId(), event);
        } catch (DataIntegrityViolationException dup) {
            log.info("Duplicate user-role-changed event {} ignored", envelope.eventId());
        }
    }

    @Transactional
    public void applyOnce(UUID eventId, UserRoleChangedEvent event) {
        if (processedEvents.existsByEventId(eventId)) {
            log.info("user-role-changed event {} already processed, skipping", eventId);
            return;
        }
        processedEvents.save(ProcessedEvent.builder().eventId(eventId).build());

        switch (event.action()) {
            case "GRANTED" -> {
                userRoles.save(UserRole.builder()
                        .userId(event.userId())
                        .roleName(event.roleName())
                        .build());
                log.info("Granted role {} to userId={} (event {})",
                        event.roleName(), event.userId(), eventId);
            }
            case "REVOKED" -> {
                int removed = userRoles.deleteByUserIdAndRoleName(event.userId(), event.roleName());
                log.info("Revoked role {} from userId={} (event {}, removed={})",
                        event.roleName(), event.userId(), eventId, removed);
            }
            default -> log.warn("user-role-changed event {} had unknown action '{}' - dropping",
                    eventId, event.action());
        }
    }
}
