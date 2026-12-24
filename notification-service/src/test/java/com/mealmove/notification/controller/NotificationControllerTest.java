package com.mealmove.notification.controller;

import com.mealmove.notification.dto.NotificationResponse;
import com.mealmove.notification.exception.NotificationNotFoundException;
import com.mealmove.notification.model.Notification;
import com.mealmove.notification.model.NotificationStatus;
import com.mealmove.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationControllerTest {

    @Mock NotificationRepository notifications;

    NotificationController controller;

    @BeforeEach
    void setUp() {
        controller = new NotificationController(notifications);
    }

    @Test
    void feed_asks_the_repo_for_status_equals_OK_only_so_failed_rows_are_hidden() {
        UUID userId = UUID.randomUUID();
        when(notifications.findByUserIdAndCodeCarryingFalseAndStatusOrderByCreatedAtDesc(
                eq(userId), eq(NotificationStatus.OK), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.<Notification>of()));

        controller.list(jwtFor(userId), Pageable.unpaged());

        ArgumentCaptor<NotificationStatus> statusCap = ArgumentCaptor.forClass(NotificationStatus.class);
        verify(notifications).findByUserIdAndCodeCarryingFalseAndStatusOrderByCreatedAtDesc(
                eq(userId), statusCap.capture(), any(Pageable.class));
        assertThat(statusCap.getValue()).isEqualTo(NotificationStatus.OK);
    }

    @Test
    void mark_read_returns_404_for_a_failed_template_row_even_when_the_user_owns_it() {
        UUID userId = UUID.randomUUID();
        UUID tombstoneId = UUID.randomUUID();
        Notification tombstone = Notification.builder()
                .id(tombstoneId).userId(userId).template("PAYOUT_CHANGE_REJECTED")
                .subject("[Template failed] PAYOUT_CHANGE_REJECTED").body("...")
                .codeCarrying(false).redacted(false)
                .status(NotificationStatus.FAILED_TEMPLATE)
                .createdAt(Instant.now())
                .build();
        when(notifications.findById(tombstoneId)).thenReturn(Optional.of(tombstone));

        assertThatThrownBy(() -> controller.markRead(jwtFor(userId), tombstoneId))
                .isInstanceOf(NotificationNotFoundException.class);
    }

    @Test
    void mark_read_still_works_for_an_OK_row_owned_by_the_caller() {
        UUID userId = UUID.randomUUID();
        UUID ok = UUID.randomUUID();
        Notification row = Notification.builder()
                .id(ok).userId(userId).template("PAYOUT_ACCOUNT_ADDED")
                .subject("x").body("y").codeCarrying(false).redacted(false)
                .status(NotificationStatus.OK).createdAt(Instant.now()).build();
        when(notifications.findById(ok)).thenReturn(Optional.of(row));

        NotificationResponse out = controller.markRead(jwtFor(userId), ok);

        assertThat(out.id()).isEqualTo(ok);
        assertThat(row.getReadAt()).isNotNull();
        verify(notifications).save(row);
    }

    private static Jwt jwtFor(UUID userId) {
        return Jwt.withTokenValue("tok").header("alg", "none").subject(userId.toString()).build();
    }
}
