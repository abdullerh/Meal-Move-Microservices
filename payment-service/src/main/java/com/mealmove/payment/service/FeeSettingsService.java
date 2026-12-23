package com.mealmove.payment.service;

import com.mealmove.payment.dto.FeeSettingsResponse;
import com.mealmove.payment.dto.UpdateFeeSettingsRequest;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PaymentFeeSettings;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentFeeSettingsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reads and updates the Paystack split-fee parameters. History is append-only: a PATCH
 * inserts a new row that becomes the live settings immediately; past rows stay in place.
 * {@link #loadCurrent() loadCurrent} is what the split calculator (step c) reads at
 * initialize time, so these values flow straight into the transaction_charge sent to
 * Paystack.
 */
@Service
@RequiredArgsConstructor
public class FeeSettingsService {

    private static final int MAX_HISTORY_PAGE_SIZE = 100;
    private static final Set<String> AUDIT_AUDIENCE = Set.of("SUPERADMIN", "FINANCE");
    private static final Set<String> AUDIT_CHANNELS = Set.of("IN_APP", "EMAIL");

    private final PaymentFeeSettingsRepository repository;
    private final OutboxWriter outbox;
    private final Clock clock;

    public FeeSettingsResponse getCurrent() {
        return FeeSettingsResponse.from(loadCurrent());
    }

    public Page<FeeSettingsResponse> getHistory(int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), MAX_HISTORY_PAGE_SIZE);
        int safePage = Math.max(page, 0);
        Pageable pageable = PageRequest.of(safePage, safeSize);
        return repository.findAllByOrderByEffectiveFromDesc(pageable)
                .map(FeeSettingsResponse::from);
    }

    @Transactional
    public FeeSettingsResponse update(UUID adminUserId, UpdateFeeSettingsRequest body) {
        // Cross-field invariant (also enforced by ck_payment_fee_cap_ge_flat in V5).
        if (body.capFeeKobo() < body.flatFeeKobo()) {
            throw ApiException.badRequest("FEE_SETTINGS_INVALID",
                    "cap_fee_kobo (" + body.capFeeKobo() + ") must be >= flat_fee_kobo ("
                            + body.flatFeeKobo() + ")");
        }
        PaymentFeeSettings previous = loadCurrent();
        Instant now = clock.instant();
        PaymentFeeSettings row = PaymentFeeSettings.builder()
                .id(UUID.randomUUID())
                .percentBps(body.percentBps())
                .flatFeeKobo(body.flatFeeKobo())
                .waiveFlatBelowKobo(body.waiveFlatBelowKobo())
                .capFeeKobo(body.capFeeKobo())
                .reason(body.reason().trim())
                .effectiveFrom(now)
                .createdBy(adminUserId)
                .createdAt(now)
                .build();
        PaymentFeeSettings saved = repository.save(row);

        // Alert everyone who can watch split-fee economics, through the outbox so the alert
        // ships only if the DB commit succeeds. Template parameters stay string-keyed to keep
        // the Jackson contract shared with notification-service (Map<String,String>) stable.
        Map<String, String> params = new LinkedHashMap<>();
        params.put("oldPercentBps", Integer.toString(previous.getPercentBps()));
        params.put("newPercentBps", Integer.toString(saved.getPercentBps()));
        params.put("oldFlatFeeKobo", Long.toString(previous.getFlatFeeKobo()));
        params.put("newFlatFeeKobo", Long.toString(saved.getFlatFeeKobo()));
        params.put("oldWaiveFlatBelowKobo", Long.toString(previous.getWaiveFlatBelowKobo()));
        params.put("newWaiveFlatBelowKobo", Long.toString(saved.getWaiveFlatBelowKobo()));
        params.put("oldCapFeeKobo", Long.toString(previous.getCapFeeKobo()));
        params.put("newCapFeeKobo", Long.toString(saved.getCapFeeKobo()));
        params.put("changedBy", adminUserId.toString());
        params.put("reason", saved.getReason());
        outbox.write("notification-requested", "PaymentFeeSettings", saved.getId().toString(),
                new NotificationRequestedEvent(null, AUDIT_AUDIENCE, AUDIT_CHANNELS,
                        "FEE_SETTINGS_CHANGED", params, now));

        return FeeSettingsResponse.from(saved);
    }

    /** For in-process use (e.g. the split calculator in step c). */
    public PaymentFeeSettings loadCurrent() {
        return repository.findTopByOrderByEffectiveFromDesc()
                .orElseThrow(() -> ApiException.serviceUnavailable("FEE_SETTINGS_MISSING",
                        "Fee settings have not been initialised"));
    }
}
