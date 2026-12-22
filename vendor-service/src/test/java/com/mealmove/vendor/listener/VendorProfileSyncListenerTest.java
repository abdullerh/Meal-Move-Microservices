package com.mealmove.vendor.listener;

import com.mealmove.vendor.enums.TrustLevel;
import com.mealmove.vendor.event.UserRoleChangedEvent;
import com.mealmove.vendor.inbox.EventEnvelope;
import com.mealmove.vendor.inbox.ProcessedEvent;
import com.mealmove.vendor.inbox.ProcessedEventRepository;
import com.mealmove.vendor.model.VendorProfile;
import com.mealmove.vendor.repository.VendorProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VendorProfileSyncListenerTest {

    @Mock VendorProfileRepository profileRepository;
    @Mock ProcessedEventRepository processedEvents;

    VendorProfileSyncListener listener;
    ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().findAndAddModules().build();
        listener = new VendorProfileSyncListener(objectMapper, profileRepository, processedEvents);
        // applyOnce() is reached through a self proxy at runtime; wire it to the instance
        // itself so the test exercises the real body rather than skipping the @Transactional
        // hop.
        ReflectionTestUtils.setField(listener, "self", listener);
    }

    @Test
    void vendorGrantedCreatesOrUpdatesProfileAtRequestedLevel() {
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant occurredAt = Instant.parse("2026-12-22T10:00:00Z");
        UserRoleChangedEvent payload = new UserRoleChangedEvent(
                userId, "VENDOR", "GRANTED", UUID.randomUUID(), "approved", "STANDARD", occurredAt);
        String raw = toJson(new EventEnvelope<>(eventId, "UserRoleChangedEvent", occurredAt, userId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(false);
        when(profileRepository.findById(userId)).thenReturn(Optional.empty());

        listener.onUserRoleChanged(raw);

        verify(processedEvents).save(any(ProcessedEvent.class));
        ArgumentCaptor<VendorProfile> profileCaptor = ArgumentCaptor.forClass(VendorProfile.class);
        verify(profileRepository).save(profileCaptor.capture());
        VendorProfile saved = profileCaptor.getValue();
        assertThat(saved.getUserId()).isEqualTo(userId);
        assertThat(saved.getTrustLevel()).isEqualTo(TrustLevel.STANDARD);
        assertThat(saved.getGrantedAt()).isEqualTo(occurredAt);
    }

    @Test
    void duplicateEventIdIsSkipped() {
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UserRoleChangedEvent payload = new UserRoleChangedEvent(
                userId, "VENDOR", "GRANTED", UUID.randomUUID(), "approved", "BASIC",
                Instant.parse("2026-12-22T10:00:00Z"));
        String raw = toJson(new EventEnvelope<>(eventId, "UserRoleChangedEvent",
                Instant.parse("2026-12-22T10:00:00Z"), userId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(true);

        listener.onUserRoleChanged(raw);

        verify(processedEvents, never()).save(any(ProcessedEvent.class));
        verify(profileRepository, never()).save(any(VendorProfile.class));
    }

    @Test
    void nonVendorRoleIsSkippedWithoutTouchingTheDb() {
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UserRoleChangedEvent payload = new UserRoleChangedEvent(
                userId, "RIDER", "GRANTED", UUID.randomUUID(), "approved", "BASIC",
                Instant.parse("2026-12-22T10:00:00Z"));
        String raw = toJson(new EventEnvelope<>(eventId, "UserRoleChangedEvent",
                Instant.parse("2026-12-22T10:00:00Z"), userId.toString(), payload));

        listener.onUserRoleChanged(raw);

        verify(processedEvents, never()).existsByEventId(any());
        verify(processedEvents, never()).save(any(ProcessedEvent.class));
        verify(profileRepository, never()).save(any(VendorProfile.class));
    }

    @Test
    void malformedJsonIsLoggedAndDropped() {
        listener.onUserRoleChanged("{ this is not json");

        verify(processedEvents, never()).existsByEventId(any());
        verify(processedEvents, never()).save(any(ProcessedEvent.class));
        verify(profileRepository, never()).save(any(VendorProfile.class));
    }

    @Test
    void backfillEventIsSkippedWithoutTouchingVendorProfile() {
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        // Same shape as a real grant, but reason=BACKFILL: the admin backfill endpoint
        // replays these for notification-service's directory and they must not create
        // or re-level a vendor_profiles row.
        UserRoleChangedEvent payload = new UserRoleChangedEvent(
                userId, "VENDOR", "GRANTED", null, "BACKFILL", "STANDARD",
                Instant.parse("2026-12-22T10:00:00Z"));
        String raw = toJson(new EventEnvelope<>(eventId, "UserRoleChangedEvent",
                Instant.parse("2026-12-22T10:00:00Z"), userId.toString(), payload));

        listener.onUserRoleChanged(raw);

        verify(processedEvents, never()).existsByEventId(any());
        verify(processedEvents, never()).save(any(ProcessedEvent.class));
        verify(profileRepository, never()).save(any(VendorProfile.class));
    }

    private String toJson(EventEnvelope<UserRoleChangedEvent> envelope) {
        return objectMapper.writeValueAsString(envelope);
    }
}
