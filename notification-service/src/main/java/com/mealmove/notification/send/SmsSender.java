package com.mealmove.notification.send;

/** A real SMS provider (e.g. Termii) replaces the dev implementation without touching callers. */
public interface SmsSender {
    void send(String phoneE164, String body);
}
