package com.mealmove.notification.repository;

import com.mealmove.notification.model.DeliveryStatus;
import com.mealmove.notification.model.NotificationDelivery;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface NotificationDeliveryRepository extends JpaRepository<NotificationDelivery, UUID> {

    /** Rows the scheduler should try to send on this tick. */
    @Query("""
        SELECT d FROM NotificationDelivery d
         WHERE d.status IN (com.mealmove.notification.model.DeliveryStatus.PENDING,
                            com.mealmove.notification.model.DeliveryStatus.FAILED)
           AND d.attempts < 5
           AND d.nextAttemptAt <= :now
         ORDER BY d.nextAttemptAt
        """)
    List<NotificationDelivery> findDue(@Param("now") Instant now, Pageable pageable);

    List<NotificationDelivery> findByNotificationId(UUID notificationId);

    /** True iff every delivery for the given notification is terminal (SENT or FAILED). */
    @Query("""
        SELECT CASE WHEN COUNT(d) = 0 THEN TRUE ELSE FALSE END
          FROM NotificationDelivery d
         WHERE d.notificationId = :id AND d.status NOT IN (
                com.mealmove.notification.model.DeliveryStatus.SENT,
                com.mealmove.notification.model.DeliveryStatus.FAILED)
        """)
    boolean allTerminalForNotification(@Param("id") UUID notificationId);
}
