package com.mealmove.notification.repository;

import com.mealmove.notification.model.Notification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {
    /**
     * The caller's own in-app feed, newest first. Code-carrying rows are excluded on the
     * DB side - they go to email/SMS only.
     */
    Page<Notification> findByUserIdAndCodeCarryingFalseOrderByCreatedAtDesc(UUID userId, Pageable pageable);
}
