-- Follow-up to Part 1. Three changes, one migration:
--  1. Store the order's payment window on the attempt row so Phase A/B don't call
--     order-service on every scheduler tick. Nullable: V1 rows have no copy and the
--     scheduler treats NULL as (initialized_at + 20m) so they still get swept.
--  2. Store the last time we re-verified an attempt with Paystack, so the sweep can
--     avoid hammering the same reference faster than mealmove.payment.verify-min-interval.
--  3. Rename the AttemptStatus value REFUNDED_DOUBLE_CHARGE -> PAID_NEEDS_REFUND. It now
--     covers every "Paystack took the money but we can't accept it" case: double-charge,
--     late-success race, mismatch-but-paid. The partial unique index stays on
--     status='SUCCESS' so a PAID_NEEDS_REFUND row never blocks a legitimate SUCCESS.

ALTER TABLE payment_attempts
    ADD COLUMN order_payment_expires_at TIMESTAMPTZ,
    ADD COLUMN last_verified_at         TIMESTAMPTZ;

-- Phase A (early catch-up) and Phase B (final sweep) both need fast lookups of attempts
-- eligible for another verify. One partial index keyed on initialized_at + last_verified_at
-- covers both phases; Postgres can read it in chronological order without a sort.
CREATE INDEX ix_payment_attempts_sweep_eligible
    ON payment_attempts (initialized_at, last_verified_at)
    WHERE status IN ('PENDING', 'ABANDONED', 'FAILED');

-- Rename the one existing enum value. REFUNDED_DOUBLE_CHARGE is kept historically only.
UPDATE payment_attempts
   SET status = 'PAID_NEEDS_REFUND'
 WHERE status = 'REFUNDED_DOUBLE_CHARGE';
