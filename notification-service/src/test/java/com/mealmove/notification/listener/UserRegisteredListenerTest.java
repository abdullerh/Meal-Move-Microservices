package com.mealmove.notification.listener;

import com.mealmove.notification.event.EventEnvelope;
import com.mealmove.notification.event.UserRegisteredEvent;
import com.mealmove.notification.inbox.ProcessedEvent;
import com.mealmove.notification.inbox.ProcessedEventRepository;
import com.mealmove.notification.model.UserContact;
import com.mealmove.notification.repository.UserContactRepository;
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
class UserRegisteredListenerTest {

    @Mock UserContactRepository contacts;
    @Mock ProcessedEventRepository processedEvents;

    UserRegisteredListener listener;
    ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().findAndAddModules().build();
        listener = new UserRegisteredListener(objectMapper, contacts, processedEvents);
        ReflectionTestUtils.setField(listener, "self", listener);
    }

    @Test
    void firstEventCreatesContact() {
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UserRegisteredEvent payload = new UserRegisteredEvent(userId, "ada@example.com", "+2348001234567",
                "Ada Lovelace", Instant.parse("2026-12-22T10:00:00Z"));
        String raw = objectMapper.writeValueAsString(new EventEnvelope<>(eventId, "UserRegisteredEvent",
                Instant.parse("2026-12-22T10:00:00Z"), userId.toString(), payload));
        when(contacts.findById(userId)).thenReturn(Optional.empty());

        listener.onUserRegistered(raw);

        verify(processedEvents).save(any(ProcessedEvent.class));
        ArgumentCaptor<UserContact> saved = ArgumentCaptor.forClass(UserContact.class);
        verify(contacts).save(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(userId);
        assertThat(saved.getValue().getEmail()).isEqualTo("ada@example.com");
        assertThat(saved.getValue().getPhone()).isEqualTo("+2348001234567");
    }

    @Test
    void duplicateEventIdIsSkipped() {
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UserRegisteredEvent payload = new UserRegisteredEvent(userId, "x@y.z", "+234",
                "X", Instant.parse("2026-12-22T10:00:00Z"));
        String raw = objectMapper.writeValueAsString(new EventEnvelope<>(eventId, "UserRegisteredEvent",
                Instant.parse("2026-12-22T10:00:00Z"), userId.toString(), payload));
        when(processedEvents.existsByEventId(eventId)).thenReturn(true);

        listener.onUserRegistered(raw);

        verify(processedEvents, never()).save(any(ProcessedEvent.class));
        verify(contacts, never()).save(any(UserContact.class));
    }

    @Test
    void malformedJsonLogsAndDrops() {
        listener.onUserRegistered("{ not json");
        verify(processedEvents, never()).existsByEventId(any());
        verify(contacts, never()).save(any(UserContact.class));
    }
}
