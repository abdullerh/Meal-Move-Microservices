package com.mealmove.notification.send;

/** SMTP in dev (Mailpit); a real provider's adapter later swaps in by config. */
public interface EmailSender {
    void send(String to, String subject, String body);
}
