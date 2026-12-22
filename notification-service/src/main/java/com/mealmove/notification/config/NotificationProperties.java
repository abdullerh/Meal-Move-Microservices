package com.mealmove.notification.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Service-level knobs for the email and SMS senders. Everything else is Spring Boot's own
 * configuration (spring.mail.*, spring.kafka.*). The SMS "inbox domain" is how we fake
 * an SMS gateway in dev - we send to {@code <phone>@<inbox-domain>} so Mailpit shows the
 * message with a recognisable subject.
 */
@Validated
@ConfigurationProperties(prefix = "notification")
public record NotificationProperties(
        @NotBlank String fromAddress,
        Sms sms) {
    public record Sms(@NotBlank String sender, @NotBlank String inboxDomain) {}
}
