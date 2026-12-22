package com.mealmove.notification.send;

import com.mealmove.notification.config.NotificationProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * Dev-only SMS "sender" that routes to Mailpit so the developer can read the text in
 * their inbox. Sends an email to {@code <phone>@<inbox-domain>} with a recognisable
 * {@code [SMS] +234...} subject. A real provider adapter (e.g. Termii) replaces this
 * class by profile without any caller change.
 */
@Component
@RequiredArgsConstructor
public class MailpitSmsSender implements SmsSender {
    private final JavaMailSender mail;
    private final NotificationProperties props;

    @Override
    public void send(String phoneE164, String body) {
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(props.sms().sender());
        msg.setTo(phoneE164.replace("+", "") + "@" + props.sms().inboxDomain());
        msg.setSubject("[SMS] " + phoneE164);
        msg.setText(body);
        mail.send(msg);
    }
}
