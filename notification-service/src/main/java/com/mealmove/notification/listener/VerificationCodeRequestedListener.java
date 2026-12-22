package com.mealmove.notification.listener;

import com.mealmove.notification.event.EventEnvelope;
import com.mealmove.notification.event.VerificationCodeRequestedEvent;
import com.mealmove.notification.inbox.ProcessedEvent;
import com.mealmove.notification.inbox.ProcessedEventRepository;
import com.mealmove.notification.model.Channel;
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

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns an OTP event into one delivery on the matching channel. Destination comes on the
 * event (auth-server already resolved it) so this flow doesn't depend on the directory.
 * Template is OTP_CODE - code-carrying, so IN_APP is skipped and the body is redacted
 * after delivery.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VerificationCodeRequestedListener {

    private static final TypeReference<EventEnvelope<VerificationCodeRequestedEvent>> TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;
    private final ProcessedEventRepository processedEvents;
    @Autowired @Lazy private VerificationCodeRequestedListener self;

    @KafkaListener(topics = "verification-code-requested", groupId = "notification-service")
    public void onVerificationCodeRequested(String raw) {
        EventEnvelope<VerificationCodeRequestedEvent> envelope;
        try {
            envelope = objectMapper.readValue(raw, TYPE);
        } catch (StreamReadException | DatabindException ex) {
            log.warn("Malformed verification-code-requested envelope dropped: {}", ex.getMessage());
            return;
        }
        VerificationCodeRequestedEvent event = envelope.payload();
        if (event == null || event.userId() == null || event.channel() == null || event.code() == null) {
            log.warn("verification-code-requested envelope {} had an unusable payload - dropping",
                    envelope.eventId());
            return;
        }
        try {
            self.applyOnce(envelope.eventId(), event);
        } catch (DataIntegrityViolationException dup) {
            log.info("Duplicate verification-code-requested event {} ignored", envelope.eventId());
        }
    }

    @Transactional
    public void applyOnce(UUID eventId, VerificationCodeRequestedEvent event) {
        if (processedEvents.existsByEventId(eventId)) {
            log.info("verification-code-requested event {} already processed, skipping", eventId);
            return;
        }
        processedEvents.save(ProcessedEvent.builder().eventId(eventId).build());

        Channel channel = switch (event.channel()) {
            case "EMAIL" -> Channel.EMAIL;
            case "PHONE" -> Channel.SMS;
            default -> null;
        };
        if (channel == null) {
            log.warn("verification-code-requested event {} had unknown channel '{}' - dropping",
                    eventId, event.channel());
            return;
        }
        // Never log the code itself: template + channel is enough for ops.
        log.info("OTP requested: eventId={} userId={} channel={}", eventId, event.userId(), channel);

        notificationService.create(event.userId(), "OTP_CODE",
                Map.of("code", event.code()),
                Set.of(channel),
                Map.of(channel, event.destination()));
    }
}
