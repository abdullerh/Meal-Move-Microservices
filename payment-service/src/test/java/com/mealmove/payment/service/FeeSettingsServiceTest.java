package com.mealmove.payment.service;

import com.mealmove.payment.dto.FeeSettingsResponse;
import com.mealmove.payment.dto.UpdateFeeSettingsRequest;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PaymentFeeSettings;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentFeeSettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FeeSettingsServiceTest {

    @Mock PaymentFeeSettingsRepository repository;
    @Mock OutboxWriter outbox;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);
    private FeeSettingsService service;

    private static final UUID ADMIN_ID = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000000");

    @BeforeEach
    void setUp() {
        service = new FeeSettingsService(repository, outbox, clock);
    }

    private PaymentFeeSettings seed() {
        return PaymentFeeSettings.builder()
                .id(UUID.fromString("00000000-0000-0000-0000-000000000001"))
                .percentBps(150)
                .flatFeeKobo(10_000L)
                .waiveFlatBelowKobo(250_000L)
                .capFeeKobo(200_000L)
                .reason(null)
                .effectiveFrom(clock.instant().minusSeconds(86_400))
                .createdBy(null)
                .createdAt(clock.instant().minusSeconds(86_400))
                .build();
    }

    @Test
    void get_current_returns_the_most_recent_row() {
        when(repository.findTopByOrderByEffectiveFromDesc()).thenReturn(Optional.of(seed()));

        FeeSettingsResponse resp = service.getCurrent();

        assertEquals(150, resp.percentBps());
        assertEquals(10_000L, resp.flatFeeKobo());
        assertEquals(250_000L, resp.waiveFlatBelowKobo());
        assertEquals(200_000L, resp.capFeeKobo());
        assertNull(resp.createdBy());
        assertNull(resp.reason());
    }

    @Test
    void get_current_without_a_row_returns_503_FEE_SETTINGS_MISSING() {
        when(repository.findTopByOrderByEffectiveFromDesc()).thenReturn(Optional.empty());

        ApiException ex = assertThrows(ApiException.class, () -> service.getCurrent());
        assertEquals("FEE_SETTINGS_MISSING", ex.getCode());
        assertEquals(503, ex.getStatus().value());
    }

    @Test
    void update_inserts_a_new_row_with_the_admin_id_reason_and_the_current_instant() {
        UpdateFeeSettingsRequest body = new UpdateFeeSettingsRequest(
                200, 15_000L, 300_000L, 250_000L, "Paystack raised rates in Dec");
        when(repository.findTopByOrderByEffectiveFromDesc()).thenReturn(Optional.of(seed()));
        when(repository.save(any(PaymentFeeSettings.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        FeeSettingsResponse resp = service.update(ADMIN_ID, body);

        ArgumentCaptor<PaymentFeeSettings> captor = ArgumentCaptor.forClass(PaymentFeeSettings.class);
        verify(repository).save(captor.capture());
        PaymentFeeSettings saved = captor.getValue();
        assertEquals(200, saved.getPercentBps());
        assertEquals(15_000L, saved.getFlatFeeKobo());
        assertEquals(300_000L, saved.getWaiveFlatBelowKobo());
        assertEquals(250_000L, saved.getCapFeeKobo());
        assertEquals("Paystack raised rates in Dec", saved.getReason());
        assertEquals(ADMIN_ID, saved.getCreatedBy());
        assertEquals(clock.instant(), saved.getEffectiveFrom());
        assertEquals(clock.instant(), saved.getCreatedAt());
        assertNotNull(saved.getId());

        assertEquals(200, resp.percentBps());
        assertEquals(ADMIN_ID, resp.createdBy());
        assertEquals("Paystack raised rates in Dec", resp.reason());
    }

    @Test
    void update_trims_leading_and_trailing_whitespace_from_reason_before_storing() {
        UpdateFeeSettingsRequest body = new UpdateFeeSettingsRequest(
                200, 15_000L, 300_000L, 250_000L, "  Paystack raised rates  ");
        when(repository.findTopByOrderByEffectiveFromDesc()).thenReturn(Optional.of(seed()));
        when(repository.save(any(PaymentFeeSettings.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service.update(ADMIN_ID, body);

        ArgumentCaptor<PaymentFeeSettings> captor = ArgumentCaptor.forClass(PaymentFeeSettings.class);
        verify(repository).save(captor.capture());
        assertEquals("Paystack raised rates", captor.getValue().getReason());
    }

    @Test
    void update_rejects_cap_below_flat_with_400_FEE_SETTINGS_INVALID() {
        UpdateFeeSettingsRequest body = new UpdateFeeSettingsRequest(
                200, 20_000L, 300_000L, 10_000L, "attempted bad config");

        ApiException ex = assertThrows(ApiException.class, () -> service.update(ADMIN_ID, body));
        assertEquals("FEE_SETTINGS_INVALID", ex.getCode());
        assertEquals(400, ex.getStatus().value());
        verifyNoInteractions(outbox);
        verify(repository, never()).save(any(PaymentFeeSettings.class));
    }

    @Test
    void update_emits_FEE_SETTINGS_CHANGED_to_superadmin_and_finance_with_in_app_and_email() {
        UpdateFeeSettingsRequest body = new UpdateFeeSettingsRequest(
                200, 15_000L, 300_000L, 250_000L, "Paystack raised rates in Dec");
        when(repository.findTopByOrderByEffectiveFromDesc()).thenReturn(Optional.of(seed()));
        when(repository.save(any(PaymentFeeSettings.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service.update(ADMIN_ID, body);

        ArgumentCaptor<NotificationRequestedEvent> notif =
                ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("PaymentFeeSettings"),
                any(String.class), notif.capture());
        NotificationRequestedEvent e = notif.getValue();
        assertNull(e.userId());
        assertEquals(Set.of("SUPERADMIN", "FINANCE"), e.audienceRoles());
        assertEquals(Set.of("IN_APP", "EMAIL"), e.channels());
        assertEquals("FEE_SETTINGS_CHANGED", e.template());
        assertEquals("150", e.params().get("oldPercentBps"));
        assertEquals("200", e.params().get("newPercentBps"));
        assertEquals("10000", e.params().get("oldFlatFeeKobo"));
        assertEquals("15000", e.params().get("newFlatFeeKobo"));
        assertEquals("250000", e.params().get("oldWaiveFlatBelowKobo"));
        assertEquals("300000", e.params().get("newWaiveFlatBelowKobo"));
        assertEquals("200000", e.params().get("oldCapFeeKobo"));
        assertEquals("250000", e.params().get("newCapFeeKobo"));
        assertEquals(ADMIN_ID.toString(), e.params().get("changedBy"));
        assertEquals("Paystack raised rates in Dec", e.params().get("reason"));
    }

    @Test
    void update_never_overwrites_history() {
        UpdateFeeSettingsRequest first = new UpdateFeeSettingsRequest(
                200, 15_000L, 300_000L, 250_000L, "raise percent");
        UpdateFeeSettingsRequest second = new UpdateFeeSettingsRequest(
                175, 12_000L, 275_000L, 220_000L, "correction");
        when(repository.findTopByOrderByEffectiveFromDesc()).thenReturn(Optional.of(seed()));
        when(repository.save(any(PaymentFeeSettings.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        FeeSettingsResponse r1 = service.update(ADMIN_ID, first);
        FeeSettingsResponse r2 = service.update(ADMIN_ID, second);

        assertNotEquals(r1.id(), r2.id());
        verify(repository, times(2)).save(any(PaymentFeeSettings.class));
    }
}
