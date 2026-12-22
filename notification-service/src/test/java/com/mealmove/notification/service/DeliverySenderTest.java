package com.mealmove.notification.service;

import com.mealmove.notification.model.Channel;
import com.mealmove.notification.model.DeliveryStatus;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationDelivery;
import com.mealmove.notification.model.UserContact;
import com.mealmove.notification.repository.NotificationDeliveryRepository;
import com.mealmove.notification.repository.NotificationRepository;
import com.mealmove.notification.repository.UserContactRepository;
import com.mealmove.notification.send.EmailSender;
import com.mealmove.notification.send.SmsSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeliverySenderTest {

    @Mock NotificationRepository notifications;
    @Mock NotificationDeliveryRepository deliveries;
    @Mock UserContactRepository contacts;
    @Mock EmailSender emailSender;
    @Mock SmsSender smsSender;

    DeliverySender sender;

    @BeforeEach
    void setUp() {
        sender = new DeliverySender(notifications, deliveries, contacts, emailSender, smsSender);
    }

    @Test
    void sendsEmailAndFlipsToSentOnSuccess() {
        UUID notificationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Notification n = Notification.builder().id(notificationId).userId(userId).template("PAYOUT_ACCOUNT_ADDED")
                .subject("S").body("B").codeCarrying(false).redacted(false).build();
        NotificationDelivery d = NotificationDelivery.builder().id(UUID.randomUUID())
                .notificationId(notificationId).channel(Channel.EMAIL).destination("user@example.com")
                .status(DeliveryStatus.PENDING).attempts(0).nextAttemptAt(Instant.now()).build();

        when(notifications.findById(notificationId)).thenReturn(Optional.of(n));

        sender.sendOne(d);

        verify(emailSender).send("user@example.com", "S", "B");
        assertThat(d.getStatus()).isEqualTo(DeliveryStatus.SENT);
        assertThat(d.getSentAt()).isNotNull();
        assertThat(d.getLastError()).isNull();
    }

    @Test
    void missingContactRequeuesWithoutBurningAttempt() {
        UUID notificationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Notification n = Notification.builder().id(notificationId).userId(userId).template("PAYOUT_ACCOUNT_ADDED")
                .subject("S").body("B").codeCarrying(false).redacted(false).build();
        NotificationDelivery d = NotificationDelivery.builder().id(UUID.randomUUID())
                .notificationId(notificationId).channel(Channel.EMAIL).destination(null)
                .status(DeliveryStatus.PENDING).attempts(0).nextAttemptAt(Instant.now()).build();

        when(notifications.findById(notificationId)).thenReturn(Optional.of(n));
        when(contacts.findById(userId)).thenReturn(Optional.empty());

        sender.sendOne(d);

        verify(emailSender, never()).send(anyString(), anyString(), anyString());
        assertThat(d.getAttempts()).isZero();
        assertThat(d.getStatus()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(d.getLastError()).isEqualTo("contact not yet synced");
        assertThat(d.getNextAttemptAt()).isAfter(Instant.now());
    }

    @Test
    void resolvesDestinationFromDirectoryWhenMissing() {
        UUID notificationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Notification n = Notification.builder().id(notificationId).userId(userId).template("PAYOUT_ACCOUNT_ADDED")
                .subject("S").body("B").codeCarrying(false).redacted(false).build();
        NotificationDelivery d = NotificationDelivery.builder().id(UUID.randomUUID())
                .notificationId(notificationId).channel(Channel.SMS).destination(null)
                .status(DeliveryStatus.PENDING).attempts(0).nextAttemptAt(Instant.now()).build();

        when(notifications.findById(notificationId)).thenReturn(Optional.of(n));
        when(contacts.findById(userId)).thenReturn(Optional.of(
                UserContact.builder().userId(userId).email("x@y").phone("+2348012345678").build()));

        sender.sendOne(d);

        verify(smsSender).send("+2348012345678", "B");
        assertThat(d.getStatus()).isEqualTo(DeliveryStatus.SENT);
        assertThat(d.getDestination()).isEqualTo("+2348012345678");
    }

    @Test
    void sendFailureIncrementsAttemptsAndSchedulesRetry() {
        UUID notificationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Notification n = Notification.builder().id(notificationId).userId(userId).template("PAYOUT_ACCOUNT_ADDED")
                .subject("S").body("B").codeCarrying(false).redacted(false).build();
        NotificationDelivery d = NotificationDelivery.builder().id(UUID.randomUUID())
                .notificationId(notificationId).channel(Channel.EMAIL).destination("a@b.c")
                .status(DeliveryStatus.PENDING).attempts(0).nextAttemptAt(Instant.now()).build();

        when(notifications.findById(notificationId)).thenReturn(Optional.of(n));
        org.mockito.Mockito.doThrow(new RuntimeException("smtp down")).when(emailSender)
                .send(anyString(), anyString(), anyString());

        sender.sendOne(d);

        assertThat(d.getAttempts()).isOne();
        assertThat(d.getStatus()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(d.getLastError()).contains("RuntimeException").contains("smtp down");
        assertThat(d.getNextAttemptAt()).isAfter(Instant.now());
    }

    @Test
    void redactsCodeCarryingNotificationAfterSuccessfulDelivery() {
        UUID notificationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Notification n = Notification.builder().id(notificationId).userId(userId).template("OTP_CODE")
                .subject("Your Meal Move code").body("Your Meal Move verification code is: 123456")
                .codeCarrying(true).redacted(false).build();
        NotificationDelivery d = NotificationDelivery.builder().id(UUID.randomUUID())
                .notificationId(notificationId).channel(Channel.EMAIL).destination("u@x.y")
                .status(DeliveryStatus.PENDING).attempts(0).nextAttemptAt(Instant.now()).build();

        when(notifications.findById(notificationId)).thenReturn(Optional.of(n));
        when(deliveries.allTerminalForNotification(notificationId)).thenReturn(true);

        sender.sendOne(d);

        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(saved.capture());
        assertThat(saved.getValue().isRedacted()).isTrue();
        assertThat(saved.getValue().getBody()).isEqualTo(TemplateRenderer.REDACTED_BODY);
        assertThat(saved.getValue().getSubject()).isEqualTo(TemplateRenderer.REDACTED_SUBJECT);
        assertThat(saved.getValue().getBody()).doesNotContain("123456");
    }
}
