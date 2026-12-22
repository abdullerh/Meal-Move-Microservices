package com.mealmove.notification.event;

import com.mealmove.notification.model.Channel;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Generic "please notify this user" request. Destination is NOT part of the shape - the
 * sender resolves it from {@code user_contacts} at send time, so a request that arrives
 * before the user-registered event just requeues.
 *
 * @param template matches a file pair in {@code notification-templates/<TEMPLATE>.subject.txt}
 *                 and {@code .body.txt}. Params fill {@code {placeholder}} tokens.
 */
public record NotificationRequestedEvent(UUID userId, Set<Channel> channels, String template,
                                         Map<String, String> params, Instant occurredAt) {}
