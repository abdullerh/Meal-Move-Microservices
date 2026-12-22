package com.mealmove.notification.service;

import com.mealmove.notification.model.Channel;
import com.mealmove.notification.model.DeliveryStatus;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationDelivery;
import com.mealmove.notification.inbox.UserRoleRepository;
import com.mealmove.notification.repository.NotificationDeliveryRepository;
import com.mealmove.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock NotificationRepository notifications;
    @Mock NotificationDeliveryRepository deliveries;
    @Mock UserRoleRepository userRoles;

    NotificationService service;

    @BeforeEach
    void setUp() {
        service = new NotificationService(notifications, deliveries, new TemplateRenderer(), userRoles);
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
}
