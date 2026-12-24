package com.mealmove.notification.service;

import com.mealmove.notification.model.Channel;
import com.mealmove.notification.model.DeliveryStatus;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationDelivery;
import com.mealmove.notification.model.NotificationStatus;
import com.mealmove.notification.model.UserContact;
import com.mealmove.notification.inbox.UserRoleRepository;
import com.mealmove.notification.repository.NotificationDeliveryRepository;
import com.mealmove.notification.repository.NotificationRepository;
import com.mealmove.notification.repository.UserContactRepository;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.Level;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock NotificationRepository notifications;
    @Mock NotificationDeliveryRepository deliveries;
    @Mock UserRoleRepository userRoles;
    @Mock UserContactRepository userContacts;

    NotificationService service;

    @BeforeEach
    void setUp() {
        service = new NotificationService(notifications, deliveries, new TemplateRenderer(),
                userRoles, userContacts);
    }

    @Test
    void codeCarryingTemplateSkipsInAppChannel() {
        service.create(UUID.randomUUID(), "OTP_CODE", Map.of("code", "111222"),
                Set.of(Channel.IN_APP, Channel.EMAIL),
                Map.of(Channel.EMAIL, "u@x.y"));

        ArgumentCaptor<Notification> noteCap = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(noteCap.capture());
        assertThat(noteCap.getValue().isCodeCarrying()).isTrue();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NotificationDelivery>> delsCap = ArgumentCaptor.forClass(List.class);
        verify(deliveries).saveAll(delsCap.capture());
        List<NotificationDelivery> rows = delsCap.getValue();
        assertThat(rows).extracting(NotificationDelivery::getChannel).containsExactly(Channel.EMAIL);
    }

    @Test
    void nonCodeTemplateWritesInAppAsSentAndQueuesEmail() {
        service.create(UUID.randomUUID(), "PAYOUT_ACCOUNT_ADDED",
                Map.of("fullName", "Ada", "bankName", "GTB", "accountLast4", "4321"),
                Set.of(Channel.IN_APP, Channel.EMAIL),
                null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NotificationDelivery>> delsCap = ArgumentCaptor.forClass(List.class);
        verify(deliveries).saveAll(delsCap.capture());
        List<NotificationDelivery> rows = delsCap.getValue();
        NotificationDelivery inApp = rows.stream().filter(r -> r.getChannel() == Channel.IN_APP).findFirst().orElseThrow();
        NotificationDelivery email = rows.stream().filter(r -> r.getChannel() == Channel.EMAIL).findFirst().orElseThrow();
        assertThat(inApp.getStatus()).isEqualTo(DeliveryStatus.SENT);
        assertThat(inApp.getSentAt()).isNotNull();
        assertThat(email.getStatus()).isEqualTo(DeliveryStatus.PENDING);
    }

    @Test
    void auto_fills_full_name_from_user_directory_when_sender_omits_it() {
        UUID userId = UUID.randomUUID();
        when(userContacts.findById(userId)).thenReturn(Optional.of(
                UserContact.builder().userId(userId).fullName("Sadiq Abdullahi Musa")
                        .email("s@x.y").phone("+2348090000011").build()));

        service.create(userId, "PAYOUT_ACCOUNT_ADDED",
                Map.of("bankName", "GTB", "accountLast4", "4321"), // no fullName
                Set.of(Channel.IN_APP, Channel.EMAIL), null);

        ArgumentCaptor<Notification> cap = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(cap.capture());
        assertThat(cap.getValue().getStatus()).isEqualTo(NotificationStatus.OK);
        assertThat(cap.getValue().getBody()).contains("Sadiq Abdullahi Musa");
    }

    @Test
    void auto_fills_full_name_when_sender_passes_a_blank_value() {
        UUID userId = UUID.randomUUID();
        when(userContacts.findById(userId)).thenReturn(Optional.of(
                UserContact.builder().userId(userId).fullName("Ada Lovelace").build()));

        service.create(userId, "PAYOUT_ACCOUNT_ADDED",
                Map.of("fullName", "   ", "bankName", "GTB", "accountLast4", "4321"),
                Set.of(Channel.IN_APP), null);

        ArgumentCaptor<Notification> cap = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(cap.capture());
        assertThat(cap.getValue().getBody()).contains("Ada Lovelace");
    }

    @Test
    void aborts_without_sending_when_full_name_is_still_missing_after_lookup() {
        UUID userId = UUID.randomUUID();
        when(userContacts.findById(userId)).thenReturn(Optional.empty()); // no directory entry
        when(userRoles.findDistinctUserIdsByRoleNameIn(Set.of("SUPERADMIN"))).thenReturn(List.of());

        service.create(userId, "PAYOUT_ACCOUNT_ADDED",
                Map.of("bankName", "GTB", "accountLast4", "4321"), // no fullName, no fallback
                Set.of(Channel.IN_APP, Channel.EMAIL), null);

        ArgumentCaptor<Notification> cap = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(cap.capture());
        Notification saved = cap.getValue();
        assertThat(saved.getStatus()).isEqualTo(NotificationStatus.FAILED_TEMPLATE);
        assertThat(saved.getSubject()).contains("PAYOUT_ACCOUNT_ADDED");
        // No delivery rows: the partition must never be blocked, but we also must not send.
        verify(deliveries, never()).saveAll(anyIterable());
    }

    @Test
    void aborts_when_a_non_full_name_placeholder_is_missing() {
        UUID userId = UUID.randomUUID();
        when(userContacts.findById(userId)).thenReturn(Optional.of(
                UserContact.builder().userId(userId).fullName("Ada").build()));
        when(userRoles.findDistinctUserIdsByRoleNameIn(Set.of("SUPERADMIN"))).thenReturn(List.of());

        service.create(userId, "PAYOUT_CHANGE_REJECTED",
                Map.of("bankName", "GTB", "accountLast4", "4321"), // reason missing
                Set.of(Channel.IN_APP), null);

        ArgumentCaptor<Notification> cap = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(cap.capture());
        assertThat(cap.getValue().getStatus()).isEqualTo(NotificationStatus.FAILED_TEMPLATE);
        verify(deliveries, never()).saveAll(anyIterable());
    }

    @Test
    void error_log_names_the_template_and_missing_keys_but_not_any_param_values() {
        Logger root = (Logger) LoggerFactory.getLogger(NotificationService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            UUID userId = UUID.randomUUID();
            when(userContacts.findById(userId)).thenReturn(Optional.of(
                    UserContact.builder().userId(userId).fullName("Ada").build()));
            when(userRoles.findDistinctUserIdsByRoleNameIn(Set.of("SUPERADMIN"))).thenReturn(List.of());

            service.create(userId, "PAYOUT_CHANGE_REJECTED",
                    // bankName contains a value that MUST NOT appear in the log line.
                    Map.of("bankName", "SECRET-BANK-VALUE", "accountLast4", "SECRET-4321"),
                    Set.of(Channel.IN_APP), null);

            ILoggingEvent error = appender.list.stream()
                    .filter(e -> e.getLevel() == Level.ERROR)
                    .findFirst().orElseThrow();
            String msg = error.getFormattedMessage();
            assertThat(msg).contains("PAYOUT_CHANGE_REJECTED").contains("reason");
            assertThat(msg).doesNotContain("SECRET-BANK-VALUE").doesNotContain("SECRET-4321");
        } finally {
            root.detachAppender(appender);
        }
    }

    @Test
    void the_template_failed_alert_never_recurses_on_itself() {
        // If somehow the alert template's own render leaves placeholders unfilled, we must
        // NOT fan out another alert - that would recurse until the stack explodes.
        UUID userId = UUID.randomUUID();

        // Call alert directly with no params - subject/body will still have {template}.
        service.create(userId, "NOTIFICATION_TEMPLATE_FAILED", Map.of(),
                Set.of(Channel.IN_APP), null);

        // Exactly one save: the tombstone. No recursive fan-out.
        ArgumentCaptor<Notification> cap = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(cap.capture());
        assertThat(cap.getValue().getStatus()).isEqualTo(NotificationStatus.FAILED_TEMPLATE);
        // No audience resolution happened - the recursion guard fired first.
        verify(userRoles, never()).findDistinctUserIdsByRoleNameIn(any());
    }
}
