package com.mealmove.payment.model;

/**
 * <ul>
 *   <li>{@code PENDING} - Paystack returned an authorization_url; we're waiting for the webhook
 *       (or the status endpoint, or the scheduler) to confirm.</li>
 *   <li>{@code SUCCESS} - verified against Paystack: status=success, matching amount/currency.
 *       At most one per order (see V1 partial unique index).</li>
 *   <li>{@code FAILED} - Paystack said failed/abandoned, OR verification was a mismatch
 *       ({@code failure_code = VERIFICATION_MISMATCH}). A {@code payment-failed} event is
 *       published only in the first case.</li>
 *   <li>{@code ABANDONED} - the attempt stayed PENDING so long the scheduler gave up on it.
 *       (Part 1 only uses FAILED; this status is reserved for later.)</li>
 *   <li>{@code REFUNDED_DOUBLE_CHARGE} - a second success arrived for an order that was
 *       already paid; this attempt was auto-refunded.</li>
 * </ul>
 */
public enum AttemptStatus { PENDING, SUCCESS, FAILED, ABANDONED, REFUNDED_DOUBLE_CHARGE }
