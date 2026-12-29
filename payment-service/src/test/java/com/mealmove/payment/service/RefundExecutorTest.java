package com.mealmove.payment.service;

import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.Refund;
import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.RefundStatus;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.RefundRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefundExecutorTest {

    @Mock RefundRepository refunds;
    @Mock PaymentAttemptRepository attempts;
    @Mock PaystackClient paystack;
    @Mock RefundService refundService;

    private RefundExecutor executor;

    private static final UUID REFUND_ID    = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ATTEMPT_ID   = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String REFERENCE  = "MM-order-1";
    private static final long AMOUNT_KOBO  = 555_000L;

    @BeforeEach
    void setUp() {
        executor = new RefundExecutor(refunds, attempts, paystack, refundService);
        when(attempts.findById(ATTEMPT_ID)).thenReturn(Optional.of(attemptStub()));
        // Default stubs so markProcessing / markFailed / scheduleRetry don't return null
        // (which would crash RefundExecutor's "adopted != null" guard and send the flow
        // down the fallback path).
        when(refundService.markProcessing(any(), anyString(), anyBoolean()))
                .thenAnswer(i -> stub(RefundStatus.REFUND_PROCESSING, i.getArgument(0)));
        when(refundService.markFailed(any(), anyString(), anyString()))
                .thenAnswer(i -> stub(RefundStatus.FAILED, i.getArgument(0)));
        when(refundService.scheduleRetry(any(), anyString(), anyString()))
                .thenAnswer(i -> stub(RefundStatus.REFUND_PENDING, i.getArgument(0)));
    }

    private static Refund stub(RefundStatus status, UUID id) {
        return Refund.builder().id(id).status(status).build();
    }

    // --- first attempt --------------------------------------------------

    @Test
    void first_call_posts_to_paystack_and_moves_to_processing() {
        Refund r = pending((short) 0);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.refund(REFERENCE, AMOUNT_KOBO))
                .thenReturn(new PaystackClient.RefundOutcome.Created("rf_123", "processing", AMOUNT_KOBO));

        executor.execute(REFUND_ID);

        verify(paystack).refund(REFERENCE, AMOUNT_KOBO);
        verify(paystack, never()).listRefunds(anyString());
        verify(refundService).markProcessing(REFUND_ID, "rf_123", false);
    }

    @Test
    void first_call_hard_4xx_marks_failed_terminal() {
        Refund r = pending((short) 0);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.refund(REFERENCE, AMOUNT_KOBO))
                .thenThrow(ApiException.unprocessable("PAYSTACK_REFUND_REJECTED", "bad amount"));

        executor.execute(REFUND_ID);

        verify(refundService).markFailed(REFUND_ID, "PAYSTACK_REFUND_REJECTED", "bad amount");
        verify(refundService, never()).scheduleRetry(any(), any(), any());
    }

    @Test
    void first_call_5xx_schedules_retry() {
        Refund r = pending((short) 0);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.refund(REFERENCE, AMOUNT_KOBO))
                .thenThrow(ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE", "boom"));

        executor.execute(REFUND_ID);

        verify(refundService).scheduleRetry(REFUND_ID, "PAYSTACK_UNAVAILABLE", "boom");
        verify(refundService, never()).markFailed(any(), any(), any());
    }

    // --- already-refunded 4xx --------------------------------------------

    @Test
    void first_call_already_refunded_adopts_matching_paystack_refund() {
        Refund r = pending((short) 0);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.refund(REFERENCE, AMOUNT_KOBO))
                .thenReturn(new PaystackClient.RefundOutcome.AlreadyRefunded(
                        "transaction_not_refundable", "Transaction has been fully refunded"));
        when(paystack.listRefunds(REFERENCE)).thenReturn(List.of(
                new PaystackClient.RefundData(99L, "processed", AMOUNT_KOBO, REFERENCE, "2026-12-27T00:00:00Z")));

        executor.execute(REFUND_ID);

        verify(refundService).markProcessing(REFUND_ID, "99", true);
        verify(refundService, never()).markFailed(any(), any(), any());
    }

    @Test
    void already_refunded_with_empty_list_schedules_retry_not_failed() {
        // Paystack's list endpoint is eventually-consistent, so an empty response right
        // after an "already refunded" 4xx is a race, not a terminal error. Retry; only
        // scheduleRetry's MAX_ATTEMPTS cap flips the row to FAILED later.
        Refund r = pending((short) 0);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.refund(REFERENCE, AMOUNT_KOBO))
                .thenReturn(new PaystackClient.RefundOutcome.AlreadyRefunded("x", "y"));
        when(paystack.listRefunds(REFERENCE)).thenReturn(List.of());

        executor.execute(REFUND_ID);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(refundService).scheduleRetry(eq(REFUND_ID), code.capture(), anyString());
        assertThat(code.getValue()).isEqualTo("PAYSTACK_ALREADY_REFUNDED_NO_LIST");
        verify(refundService, never()).markFailed(any(), any(), any());
    }

    // --- retry path (attempt_count > 0) ---------------------------------

    @Test
    void retry_lists_first_and_adopts_without_posting_a_second_refund() {
        Refund r = pending((short) 2);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.listRefunds(REFERENCE)).thenReturn(List.of(
                new PaystackClient.RefundData(77L, "processed", AMOUNT_KOBO, REFERENCE, "2026-12-27T00:00:00Z")));

        executor.execute(REFUND_ID);

        verify(paystack).listRefunds(REFERENCE);
        verify(paystack, never()).refund(anyString(), anyLong());
        verify(refundService).markProcessing(REFUND_ID, "77", true);
    }

    @Test
    void retry_with_empty_list_falls_back_to_posting_a_new_refund() {
        Refund r = pending((short) 1);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.listRefunds(REFERENCE)).thenReturn(List.of());
        when(paystack.refund(REFERENCE, AMOUNT_KOBO))
                .thenReturn(new PaystackClient.RefundOutcome.Created("rf_fresh", "processing", AMOUNT_KOBO));

        executor.execute(REFUND_ID);

        verify(paystack).listRefunds(REFERENCE);
        verify(paystack).refund(REFERENCE, AMOUNT_KOBO);
        verify(refundService).markProcessing(REFUND_ID, "rf_fresh", false);
    }

    @Test
    void retry_when_list_itself_fails_schedules_retry_and_does_not_post() {
        Refund r = pending((short) 1);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        when(paystack.listRefunds(REFERENCE))
                .thenThrow(ApiException.serviceUnavailable("PAYMENT_PROVIDER_UNAVAILABLE", "boom"));

        executor.execute(REFUND_ID);

        verify(refundService).scheduleRetry(REFUND_ID, "PAYSTACK_UNAVAILABLE_LIST", "boom");
        verify(paystack, never()).refund(anyString(), anyLong());
    }

    @Test
    void retry_adoption_ignores_a_paystack_refund_whose_amount_doesnt_match() {
        Refund r = pending((short) 1);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));
        // Paystack has a tiny different refund on this transaction: don't adopt.
        when(paystack.listRefunds(REFERENCE)).thenReturn(List.of(
                new PaystackClient.RefundData(77L, "processed", AMOUNT_KOBO - 1, REFERENCE, "2026-12-27T00:00:00Z")));
        when(paystack.refund(REFERENCE, AMOUNT_KOBO))
                .thenReturn(new PaystackClient.RefundOutcome.Created("rf_fresh", "processing", AMOUNT_KOBO));

        executor.execute(REFUND_ID);

        verify(paystack).refund(REFERENCE, AMOUNT_KOBO);
    }

    // --- noop paths -----------------------------------------------------

    @Test
    void execute_on_a_non_pending_refund_is_a_noop() {
        Refund r = pending((short) 0);
        r.setStatus(RefundStatus.REFUND_PROCESSING);
        when(refunds.findById(REFUND_ID)).thenReturn(Optional.of(r));

        executor.execute(REFUND_ID);

        verify(paystack, never()).refund(anyString(), anyLong());
        verify(paystack, never()).listRefunds(anyString());
        verify(refundService, never()).markProcessing(any(), anyString(), anyBoolean());
    }

    // --- fixtures -------------------------------------------------------

    private Refund pending(short attemptCount) {
        return Refund.builder()
                .id(REFUND_ID)
                .paymentAttemptId(ATTEMPT_ID)
                .amountKobo(AMOUNT_KOBO)
                .reason(RefundReason.VENDOR_REJECTION)
                .status(RefundStatus.REFUND_PENDING)
                .adopted(false)
                .attemptCount(attemptCount)
                .nextRetryAt(Instant.now())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private PaymentAttempt attemptStub() {
        return PaymentAttempt.builder()
                .id(ATTEMPT_ID)
                .reference(REFERENCE)
                .orderId(UUID.randomUUID())
                .customerId(UUID.randomUUID())
                .attemptNo(1)
                .amountKobo(AMOUNT_KOBO)
                .currency("NGN")
                .status(com.mealmove.payment.model.AttemptStatus.SUCCESS)
                .initializedAt(Instant.now())
                .build();
    }
}
