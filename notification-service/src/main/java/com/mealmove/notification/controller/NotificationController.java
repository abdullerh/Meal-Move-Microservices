package com.mealmove.notification.controller;

import com.mealmove.notification.dto.NotificationResponse;
import com.mealmove.notification.exception.NotificationNotFoundException;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationStatus;
import com.mealmove.notification.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationRepository notifications;

    /**
     * Mine, newest first. Scoped strictly to the JWT subject - another user's notifications
     * are never returned, regardless of the id-space.
     */
    @GetMapping
    public Page<NotificationResponse> list(@AuthenticationPrincipal Jwt jwt,
                                           @PageableDefault(size = 20) Pageable pageable) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        return notifications.findByUserIdAndCodeCarryingFalseAndStatusOrderByCreatedAtDesc(
                        callerId, NotificationStatus.OK, pageable)
                .map(NotificationResponse::from);
    }

    /**
     * Mark one of my notifications read. A row that belongs to someone else returns 404
     * (not 403) so a stranger can't tell existing-but-not-yours from doesn't-exist. A
     * FAILED_TEMPLATE tombstone is also hidden from the user: that row is only for admins
     * and logs, so it never enters the in-app feed nor the mark-read surface.
     */
    @PatchMapping("/{id}/read")
    @Transactional
    public NotificationResponse markRead(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        Notification n = notifications.findById(id)
                .filter(row -> row.getUserId().equals(callerId)
                        && !row.isCodeCarrying()
                        && row.getStatus() == NotificationStatus.OK)
                .orElseThrow(NotificationNotFoundException::new);
        if (n.getReadAt() == null) {
            n.setReadAt(Instant.now());
            notifications.save(n);
        }
        return NotificationResponse.from(n);
    }
}
