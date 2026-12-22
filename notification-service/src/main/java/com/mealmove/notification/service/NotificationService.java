package com.mealmove.notification.service;

import com.mealmove.notification.inbox.UserRoleRepository;
import com.mealmove.notification.model.Channel;
import com.mealmove.notification.model.DeliveryStatus;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationDelivery;
import com.mealmove.notification.repository.NotificationDeliveryRepository;
import com.mealmove.notification.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The single write-side entry point for creating notifications and their per-channel
 * deliveries. Listeners prepare the data (template, params, channels, destination hints)
 * and call {@link #create}; the sender scheduler drives the EMAIL/SMS rows.
 *
 * <p>Idempotency is enforced one level up: listeners insert the envelope's eventId into
 * {@code processed_events} before calling us, and the whole thing runs in one transaction.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notifications;
    private final NotificationDeliveryRepository deliveries;
    private final TemplateRenderer templates;
    private final UserRoleRepository userRoles;

    /**
     * Creates one notification row and one delivery per requested channel. Destinations
     * passed in override the directory (used by VerificationCodeRequestedEvent, which
     * already carries its own). For the generic topic, destination comes in null and the
     * sender looks it up at send time.
     *
     * @return the new notification id
     */
    @Transactional
    public UUID create(UUID userId, String template, Map<String, String> params,
                       Set<Channel> requestedChannels, Map<Channel, String> destinations) {
        boolean codeCarrying = templates.isCodeCarrying(template);
        Set<Channel> channels = effectiveChannels(requestedChannels, codeCarrying);
        String subject = templates.renderSubject(template, params);
        String body = templates.renderBody(template, params);

        UUID notificationId = UUID.randomUUID();
        Notification n = Notification.builder()
                .id(notificationId)
                .userId(userId)
                .template(template)
                .subject(subject)
                .body(body)
                .codeCarrying(codeCarrying)
                .redacted(false)
                .build();
        notifications.save(n);

        List<NotificationDelivery> rows = new ArrayList<>();
        Instant now = Instant.now();
        for (Channel c : channels) {
            String destination = destinations == null ? null : destinations.get(c);
            boolean inApp = c == Channel.IN_APP;
            rows.add(NotificationDelivery.builder()
                    .id(UUID.randomUUID())
                    .notificationId(notificationId)
                    .channel(c)
                    .destination(destination)
                    // IN_APP is "delivered" the moment the row is written - the user reads it by
                    // calling GET /notifications. Only EMAIL and SMS need the scheduler.
                    .status(inApp ? DeliveryStatus.SENT : DeliveryStatus.PENDING)
                    .attempts(0)
                    .nextAttemptAt(now)
                    .sentAt(inApp ? now : null)
                    .build());
        }
        deliveries.saveAll(rows);

        log.info("Created notification {} for userId={} template={} channels={} codeCarrying={}",
                notificationId, userId, template, channels, codeCarrying);
        return notificationId;
    }

    /** Code-carrying templates skip IN_APP entirely so the body never ends up in the user's feed. */
    private static Set<Channel> effectiveChannels(Set<Channel> requested, boolean codeCarrying) {
        if (!codeCarrying) return requested;
        Set<Channel> filtered = new java.util.LinkedHashSet<>(requested);
        filtered.remove(Channel.IN_APP);
        return filtered;
    }

    /**
     * Fan-out variant: resolves an audience (users holding any of the given roles) to a
     * distinct list of userIds, then creates one notification per user. Destination
     * resolution happens at send time, as usual.
     *
     * @return the list of notification ids created, one per matched user
     */
    @Transactional
    public List<UUID> createForAudience(Set<String> audienceRoles, String template,
                                        Map<String, String> params, Set<Channel> channels) {
        if (audienceRoles == null || audienceRoles.isEmpty()) {
            log.warn("createForAudience called with no roles - nothing to send");
            return List.of();
        }
        List<UUID> userIds = userRoles.findDistinctUserIdsByRoleNameIn(audienceRoles);
        log.info("Fan-out audienceRoles={} -> {} user(s) template={}",
                audienceRoles, userIds.size(), template);
        List<UUID> notificationIds = new ArrayList<>(userIds.size());
        for (UUID userId : userIds) {
            notificationIds.add(create(userId, template, params, channels, null));
        }
        return notificationIds;
    }
}
