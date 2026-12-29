package com.mealmove.payment.service;

import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.Refund;
import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.RefundStatus;
import com.mealmove.payment.repository.RefundRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefundServiceTest {

    @Mock RefundRepository refunds;
    @Mock VendorDebtService vendorDebts;
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-28T10:00:00Z"), ZoneOffset.UTC);

    private RefundService service;

    @BeforeEach
    void setUp() {
        service = new RefundService(refunds, vendorDebts, clock);
        when(refunds.save(any(Refund.class))).thenAnswer(i -> i.getArgument(0));
    }

    // --- open ------------------------------------------------------------

    @Test
    void open_vendor_rejection_starts_pending_due_immediately() {
        UUID attemptId = UUID.randomUUID();
        when(refunds.findByPaymentAttemptId(attemptId)).thenReturn(Optional.empty());

        Refund r = service.open(attemptId, 555_000L, RefundReason.VENDOR_REJECTION);

        assertThat(r.getStatus()).isEqualTo(RefundStatus.REFUND_PENDING);
        assertThat(r.getReason()).isEqualTo(RefundReason.VENDOR_REJECTION);
        assertThat(r.getAmountKobo()).isEqualTo(555_000L);
        assertThat(r.getAttemptCount()).isZero();
        assertThat(r.getNextRetryAt()).isEqualTo(clock.instant());
        assertThat(r.getFinalizedAt()).isNull();
        assertThat(r.isAdopted()).isFalse();
    }

    @Test
    void open_mismatch_starts_pending_so_the_refund_runs_automatically() {
        // Part 1 decided mismatches refund automatically (see WebhookService). The caller passes
        // the Paystack-actual amount, which may differ from amount_kobo on the attempt.
        UUID attemptId = UUID.randomUUID();
        when(refunds.findByPaymentAttemptId(attemptId)).thenReturn(Optional.empty());

        Refund r = service.open(attemptId, 499_999L, RefundReason.MISMATCH);

        assertThat(r.getStatus()).isEqualTo(RefundStatus.REFUND_PENDING);
        assertThat(r.getAmountKobo()).isEqualTo(499_999L);
        assertThat(r.getNextRetryAt()).isEqualTo(clock.instant());
        assertThat(r.getAttemptCount()).isZero();
    }

    @Test
    void open_double_charge_still_starts_pending() {
        UUID attemptId = UUID.randomUUID();
        when(refunds.findByPaymentAttemptId(attemptId)).thenReturn(Optional.empty());

        Refund r = service.open(attemptId, 555_000L, RefundReason.DOUBLE_CHARGE);

        assertThat(r.getStatus()).isEqualTo(RefundStatus.REFUND_PENDING);
        assertThat(r.getNextRetryAt()).isEqualTo(clock.instant());
    }

    @Test
    void open_twice_for_same_attempt_conflicts() {
        UUID attemptId = UUID.randomUUID();
        when(refunds.findByPaymentAttemptId(attemptId))
                .thenReturn(Optional.of(Refund.builder().build()));

        assertThatThrownBy(() -> service.open(attemptId, 100L, RefundReason.LATE_PAYMENT))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo("REFUND_ALREADY_EXISTS");
    }

    // --- openOnHold -----------------------------------------------------

    @Test
    void open_on_hold_starts_on_hold_with_no_retry_and_records_the_reason() {
        UUID attemptId = UUID.randomUUID();
        when(refunds.findByPaymentAttemptId(attemptId)).thenReturn(Optional.empty());

        Refund r = service.openOnHold(attemptId, 555_000L, RefundReason.VENDOR_REJECTION,
                "REASON_FEEBEARER_MISMATCH",
                "event reason=VENDOR_REJECTED feeBearer=PLATFORM");

        assertThat(r.getStatus()).isEqualTo(RefundStatus.ON_HOLD);
        assertThat(r.getNextRetryAt()).isNull();
        assertThat(r.getAttemptCount()).isZero();
        assertThat(r.getFailureCode()).isEqualTo("REASON_FEEBEARER_MISMATCH");
        assertThat(r.getFailureMessage()).contains("VENDOR_REJECTED").contains("PLATFORM");
        // The reason stays what order-service claimed, not overwritten.
        assertThat(r.getReason()).isEqualTo(RefundReason.VENDOR_REJECTION);
    }

    @Test
    void open_on_hold_twice_for_same_attempt_conflicts() {
        UUID attemptId = UUID.randomUUID();
        when(refunds.findByPaymentAttemptId(attemptId))
                .thenReturn(Optional.of(Refund.builder().build()));

        assertThatThrownBy(() -> service.openOnHold(attemptId, 100L,
                RefundReason.LATE_PAYMENT, "x", "y"))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo("REFUND_ALREADY_EXISTS");
    }

    // --- markProcessing --------------------------------------------------

    @Test
    void mark_processing_sets_paystack_id_and_clears_retry_fields() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 2, Instant.parse("2026-12-28T10:05:00Z"));
        stored.setFailureCode("STUB"); stored.setFailureMessage("stub");
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        Refund r = service.markProcessing(id, "rf_test_abc", false);

        assertThat(r.getStatus()).isEqualTo(RefundStatus.REFUND_PROCESSING);
        assertThat(r.getPaystackRefundId()).isEqualTo("rf_test_abc");
        assertThat(r.getNextRetryAt()).isNull();
        assertThat(r.getFailureCode()).isNull();
        assertThat(r.getFailureMessage()).isNull();
        assertThat(r.isAdopted()).isFalse();
    }

    @Test
    void mark_processing_preserves_adopted_flag_when_set() {
        UUID id = UUID.randomUUID();
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(pending(id, (short) 0, clock.instant())));

        Refund r = service.markProcessing(id, "rf_adopted", true);
        assertThat(r.isAdopted()).isTrue();
    }

    @Test
    void mark_processing_refused_when_already_terminal() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 0, clock.instant());
        stored.setStatus(RefundStatus.REFUNDED);
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.markProcessing(id, "rf_x", false))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void mark_processing_refused_when_on_hold() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 0, null);
        stored.setStatus(RefundStatus.ON_HOLD);
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.markProcessing(id, "rf_x", false))
                .isInstanceOf(IllegalStateException.class);
    }

    // --- markRefunded / markFailed --------------------------------------

    @Test
    void mark_refunded_sets_terminal_state_and_finalized_at() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 0, clock.instant());
        stored.setStatus(RefundStatus.REFUND_PROCESSING);
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        Refund r = service.markRefunded(id);

        assertThat(r.getStatus()).isEqualTo(RefundStatus.REFUNDED);
        assertThat(r.getFinalizedAt()).isEqualTo(clock.instant());
        assertThat(r.getNextRetryAt()).isNull();
    }

    @Test
    void mark_failed_records_reason_and_finalizes() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 1, clock.instant());
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        Refund r = service.markFailed(id, "paystack_4xx", "bad params");

        assertThat(r.getStatus()).isEqualTo(RefundStatus.FAILED);
        assertThat(r.getFailureCode()).isEqualTo("paystack_4xx");
        assertThat(r.getFailureMessage()).isEqualTo("bad params");
        assertThat(r.getFinalizedAt()).isEqualTo(clock.instant());
        assertThat(r.getNextRetryAt()).isNull();
    }

    @Test
    void mark_refunded_refused_when_already_failed() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 0, clock.instant());
        stored.setStatus(RefundStatus.FAILED);
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.markRefunded(id)).isInstanceOf(IllegalStateException.class);
    }

    // --- scheduleRetry backoff progression ------------------------------

    @Test
    void schedule_retry_walks_30s_2m_10m_1h_then_fails_on_the_fifth_attempt() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 0, clock.instant());
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        Duration[] expectedWaits = {
                Duration.ofSeconds(30), Duration.ofMinutes(2),
                Duration.ofMinutes(10), Duration.ofHours(1),
        };
        for (int i = 0; i < expectedWaits.length; i++) {
            Refund r = service.scheduleRetry(id, "paystack_5xx", "boom");
            assertThat(r.getAttemptCount()).as("attempt_count after call %d", i + 1).isEqualTo((short) (i + 1));
            assertThat(r.getStatus()).isEqualTo(RefundStatus.REFUND_PENDING);
            assertThat(r.getNextRetryAt()).isEqualTo(clock.instant().plus(expectedWaits[i]));
        }
        // Fifth attempt - the one that trips MAX_ATTEMPTS and flips to FAILED.
        Refund r = service.scheduleRetry(id, "paystack_5xx", "boom");
        assertThat(r.getAttemptCount()).isEqualTo((short) 5);
        assertThat(r.getStatus()).isEqualTo(RefundStatus.FAILED);
        assertThat(r.getNextRetryAt()).isNull();
        assertThat(r.getFinalizedAt()).isEqualTo(clock.instant());
    }

    @Test
    void schedule_retry_refused_from_non_pending() {
        UUID id = UUID.randomUUID();
        Refund stored = pending(id, (short) 0, clock.instant());
        stored.setStatus(RefundStatus.REFUND_PROCESSING);
        when(refunds.findByIdForUpdate(id)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.scheduleRetry(id, "paystack_5xx", "boom"))
                .isInstanceOf(IllegalStateException.class);
    }

    // --- scan helpers ---------------------------------------------------

    @Test
    void due_for_retry_delegates_to_repo_with_pending_and_now() {
        service.dueForRetry();
        ArgumentCaptor<RefundStatus> status = ArgumentCaptor.forClass(RefundStatus.class);
        ArgumentCaptor<Instant> now = ArgumentCaptor.forClass(Instant.class);
        org.mockito.Mockito.verify(refunds).findPendingDue(status.capture(), now.capture());
        assertThat(status.getValue()).isEqualTo(RefundStatus.REFUND_PENDING);
        assertThat(now.getValue()).isEqualTo(clock.instant());
    }

    @Test
    void on_hold_due_for_realert_uses_cutoff_relative_to_the_clock() {
        service.onHoldDueForRealert(Duration.ofHours(24));
        ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
        org.mockito.Mockito.verify(refunds).findOnHoldNeedingAlert(cutoff.capture());
        assertThat(cutoff.getValue()).isEqualTo(clock.instant().minus(Duration.ofHours(24)));
    }

    // --- fixture --------------------------------------------------------

    private Refund pending(UUID id, short attemptCount, Instant nextRetryAt) {
        return Refund.builder()
                .id(id)
                .paymentAttemptId(UUID.randomUUID())
                .amountKobo(555_000L)
                .reason(RefundReason.VENDOR_REJECTION)
                .status(RefundStatus.REFUND_PENDING)
                .adopted(false)
                .attemptCount(attemptCount)
                .nextRetryAt(nextRetryAt)
                .createdAt(clock.instant().minusSeconds(60))
                .updatedAt(clock.instant().minusSeconds(60))
                .build();
    }
}
