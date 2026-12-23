package com.mealmove.payment.model;

/**
 * Terminal values: SUCCESS, PAID_NEEDS_REFUND, FAILED, ABANDONED.
 * <ul>
 *   <li>{@code PENDING} - Paystack returned an authorization_url; we're waiting for the webhook
 *       (or the status endpoint, or the scheduler) to confirm. Only Phase B may move this to
 *       a terminal non-success state (ABANDONED).</li>
 *   <li>{@code SUCCESS} - verified against Paystack: status=success, matching amount/currency.
 *       At most one per order (see V1 partial unique index).</li>
 *   <li>{@code PAID_NEEDS_REFUND} - Paystack took the money but we can't honour it on this
 *       attempt: another attempt for the order already won (double-charge or race), or
 *       the amount/currency didn't match. Row sits outside the partial unique index, so it
 *       never blocks a legitimate SUCCESS. {@code needs_refund=true}; Part 3 refunds it.</li>
 *   <li>{@code FAILED} - Paystack said {@code status=failed} or {@code reversed}; customer
 *       card was turned down. A {@code payment-failed} event is published only from the
 *       webhook path (never from the scheduler per the rules in
 *       {@link com.mealmove.payment.service.WebhookService.ApplyMode}).</li>
 *   <li>{@code ABANDONED} - the attempt reached Phase B (window closed + grace) without a
 *       success verify, or Paystack reports NOT_FOUND. No event published; the customer
 *       never got charged.</li>
 * </ul>
 */
public enum AttemptStatus { PENDING, SUCCESS, PAID_NEEDS_REFUND, FAILED, ABANDONED }
