package com.mealmove.authorization.event;

import com.mealmove.authorization.config.OtpProperties;
import com.mealmove.authorization.outbox.OutboxWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Writes Auth domain events to the transactional outbox. Runs inside the calling service's
 * @Transactional, so the outbox row commits with the state change that produced it; a
 * separate relay pushes the row to Kafka afterwards.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaAuthEventPublisher implements AuthEventPublisher {
    private final OutboxWriter outbox;
    private final OtpProperties otpProperties;

    @Override
    public void publish(UserRegisteredEvent event) {
        outbox.write("user-registered", "User", event.userId().toString(), event);
    }

    @Override
    public void publish(VerificationCodeRequestedEvent event) {
        outbox.write("verification-code-requested", "User", event.userId().toString(), event);
        if (otpProperties.logCodes()) {
            log.warn("[DEV ONLY] {} code for user {}: {} (expires {})",
                    event.channel(), event.userId(), event.code(), event.expiresAt());
        }
    }

    @Override
    public void publish(UserRoleChangedEvent event) {
        outbox.write("user-role-changed", "User", event.userId().toString(), event);
    }
}
