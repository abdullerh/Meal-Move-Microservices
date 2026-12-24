package com.mealmove.notification.service;

import com.mealmove.notification.inbox.UserRoleRepository;
import com.mealmove.notification.model.Channel;
import com.mealmove.notification.model.DeliveryStatus;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationDelivery;
import com.mealmove.notification.model.NotificationStatus;
import com.mealmove.notification.repository.NotificationDeliveryRepository;
import com.mealmove.notification.repository.NotificationRepository;
import com.mealmove.notification.repository.UserContactRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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

    /** Sent when a real template leaves {placeholder}s unfilled - alerts SUPERADMIN in-app. */
    public static final String TEMPLATE_FAILED_ALERT = "NOTIFICATION_TEMPLATE_FAILED";

    private final NotificationRepository notifications;
    private final NotificationDeliveryRepository deliveries;
    private final TemplateRenderer templates;
    private final UserRoleRepository userRoles;
    private final UserContactRepository userContacts;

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

        Map<String, String> effectiveParams = autoFillFullName(userId, params);
        String subject = templates.renderSubject(template, effectiveParams);
        String body = templates.renderBody(template, effectiveParams);

        Set<String> missing = TemplateRenderer.findUnfilledPlaceholders(subject, body);
        if (!missing.isEmpty()) {
            return persistFailedTemplate(userId, template, missing);
        }

        UUID notificationId = UUID.randomUUID();
        Notification n = Notification.builder()
                .id(notificationId)
                .userId(userId)
                .template(template)
                .subject(subject)
                .body(body)
                .codeCarrying(codeCarrying)
                .redacted(false)
                .status(NotificationStatus.OK)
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

    /**
     * Adds {@code fullName} to the params from the user directory when the sender omitted it
     * or passed a blank value. Only a non-blank directory value is used - a missing or blank
     * directory value leaves the key out so the unfilled-placeholder scan can catch it.
     */
    private Map<String, String> autoFillFullName(UUID userId, Map<String, String> params) {
        Map<String, String> effective = params == null ? new LinkedHashMap<>() : new LinkedHashMap<>(params);
        String given = effective.get("fullName");
        if (given != null && !given.isBlank()) return effective;
        if (userId == null) return effective;
        userContacts.findById(userId).ifPresent(c -> {
            String fn = c.getFullName();
            if (fn != null && !fn.isBlank()) effective.put("fullName", fn);
        });
        return effective;
    }

    /**
     * Saves a tombstone notification with status {@code FAILED_TEMPLATE} and no deliveries,
     * logs the template name and the missing keys at ERROR (never any values), and alerts
     * SUPERADMIN in-app. Returns the tombstone id so the caller still gets a UUID. Called
     * from inside the main tx so the tombstone commits with the listener's processed_events
     * marker - the Kafka message is not retried, and the partition is not blocked.
     */
    private UUID persistFailedTemplate(UUID userId, String template, Set<String> missing) {
        UUID id = UUID.randomUUID();
        Notification n = Notification.builder()
                .id(id)
                .userId(userId == null ? new UUID(0L, 0L) : userId)
                .template(template)
                .subject("[Template failed] " + template)
                .body("Internal error: template " + template + " had unfilled placeholder(s). See logs.")
                .codeCarrying(false)
                .redacted(false)
                .status(NotificationStatus.FAILED_TEMPLATE)
                .build();
        notifications.save(n);
        log.error("Template render failed - tombstoned notification {} for template={} missingKeys={}",
                id, template, missing);

        // Avoid infinite recursion: never emit a template-failed alert for the alert itself.
        if (!TEMPLATE_FAILED_ALERT.equals(template)) {
            createForAudience(Set.of("SUPERADMIN"), TEMPLATE_FAILED_ALERT,
                    Map.of("template", template), Set.of(Channel.IN_APP));
        }
        return id;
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
