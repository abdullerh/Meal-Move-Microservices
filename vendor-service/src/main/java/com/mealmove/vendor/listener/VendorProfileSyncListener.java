package com.mealmove.vendor.listener;

import com.mealmove.vendor.enums.TrustLevel;
import com.mealmove.vendor.event.UserRoleChangedEvent;
import com.mealmove.vendor.inbox.EventEnvelope;
import com.mealmove.vendor.inbox.ProcessedEvent;
import com.mealmove.vendor.inbox.ProcessedEventRepository;
import com.mealmove.vendor.model.VendorProfile;
import com.mealmove.vendor.repository.VendorProfileRepository;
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
 * Keeps vendor_profiles (the trust badge) in sync with auth-server's approval decisions.
 *
 * <p>The listener receives the raw envelope JSON (StringDeserializer) and parses it into
 * {@code EventEnvelope<UserRoleChangedEvent>}. The envelope's {@code eventId} is recorded
 * in {@code processed_events} inside the same transaction as the profile change, so a
 * duplicate delivery (the outbox is at-least-once) is a no-op.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VendorProfileSyncListener {

    private static final TypeReference<EventEnvelope<UserRoleChangedEvent>> TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final VendorProfileRepository vendorProfileRepository;
    private final ProcessedEventRepository processedEvents;
    /** Self-reference so applyOnce() goes through the proxy and @Transactional actually applies. */
    @Autowired @Lazy private VendorProfileSyncListener self;

    @KafkaListener(topics = "user-role-changed", groupId = "vendor-service")
    public void onUserRoleChanged(String raw) {
        EventEnvelope<UserRoleChangedEvent> envelope;
        try {
            envelope = objectMapper.readValue(raw, TYPE);
        } catch (StreamReadException | DatabindException ex) {
            // Visible failure instead of a silent drop: a malformed envelope means someone
            // changed the wire contract. Alert on this before the consumer group falls behind.
            log.warn("Malformed user-role-changed envelope dropped: {}", ex.getMessage());
            return;
        }
        UserRoleChangedEvent event = envelope.payload();
        if (event == null) {
            log.warn("user-role-changed envelope {} had no payload - dropping", envelope.eventId());
            return;
        }
        if (!"VENDOR".equals(event.roleName()) || !"GRANTED".equals(event.action())) {
            log.info("Skipping user-role-changed event {} (role={}, action={})",
                    envelope.eventId(), event.roleName(), event.action());
            return;
        }
        // Backfill events are replayed GRANTEDs for directory rehydration (see
        // auth-server's AdminService.republishRegistered). They must not create or
        // re-level a vendor_profiles row, because trust_level is set once on the
        // original approval and shouldn't move just because an admin ran a backfill.
        if ("BACKFILL".equals(event.reason())) {
            log.info("Skipping backfill user-role-changed event {} (userId={}, role={})",
                    envelope.eventId(), event.userId(), event.roleName());
            return;
        }
        if (event.level() == null) {
            log.warn("user-role-changed event {} for VENDOR had no level - skipping sync", envelope.eventId());
            return;
        }
        try {
            self.applyOnce(envelope.eventId(), event);
        } catch (DataIntegrityViolationException dup) {
            // Lost the PK race with a concurrent duplicate; already handled.
            log.info("Duplicate user-role-changed event {} ignored", envelope.eventId());
        }
    }

    /** Dedupe + profile update in one tx: the PK on processed_events makes a replay a rollback. */
    @Transactional
    public void applyOnce(UUID eventId, UserRoleChangedEvent event) {
        if (processedEvents.existsByEventId(eventId)) {
            log.info("user-role-changed event {} already processed, skipping", eventId);
            return;
        }
        processedEvents.save(ProcessedEvent.builder().eventId(eventId).build());

        VendorProfile profile = vendorProfileRepository.findById(event.userId())
                .orElseGet(() -> VendorProfile.builder().userId(event.userId()).build());
        profile.setTrustLevel(TrustLevel.valueOf(event.level()));
        profile.setGrantedAt(event.occurredAt());
        vendorProfileRepository.save(profile);

        log.info("Handled user-role-changed event {}: userId={}, role={}, action={}, level={}",
                eventId, event.userId(), event.roleName(), event.action(), event.level());
    }
}
