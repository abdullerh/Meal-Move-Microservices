package com.mealmove.notification.event;

import com.mealmove.notification.model.Channel;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Generic "please notify" request. Exactly ONE of {@code userId} and {@code audienceRoles}
 * must be set:
 * <ul>
 *   <li>{@code userId} - send to one specific user;</li>
 *   <li>{@code audienceRoles} - fan out to every user currently holding any of these roles
 *       (e.g. {@code ["SUPERADMIN","FINANCE"]} for ADMIN_ALERT).</li>
 * </ul>
 * Destination is NOT part of the shape - the sender resolves it from the directory at
 * send time so a request that beats user-registered just requeues.
 */
public record NotificationRequestedEvent(UUID userId, Set<String> audienceRoles,
                                         Set<Channel> channels, String template,
                                         Map<String, String> params, Instant occurredAt) {}
