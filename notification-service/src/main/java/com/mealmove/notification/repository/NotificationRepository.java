package com.mealmove.notification.repository;

import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {
    /**
     * The caller's own in-app feed, newest first. Code-carrying rows are excluded on the
     * DB side - they go to email/SMS only. FAILED_TEMPLATE rows are also excluded; they
     * exist for admins and logs, never for the end user's feed or count.
     */
    Page<Notification> findByUserIdAndCodeCarryingFalseAndStatusOrderByCreatedAtDesc(
            UUID userId, NotificationStatus status, Pageable pageable);
}
