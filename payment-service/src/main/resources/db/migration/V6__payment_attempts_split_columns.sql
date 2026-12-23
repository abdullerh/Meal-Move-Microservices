-- Split-on-initialize columns. V1 attempts had no split (Part 1); every post-Part-2
-- initialize now reads the restaurant's ACTIVE primary payout account, computes a
-- transaction_charge via SplitCalculator, and stores the inputs on the attempt row so
-- later refunds and reconciliation can re-derive what was sent to Paystack.
--
-- All kobo columns stay nullable because pre-Part-2 rows don't have them; carry_over
-- is NOT NULL DEFAULT 0 so the invariant "every attempt either carries an excess or
-- has none" is explicit.
ALTER TABLE payment_attempts
    ADD COLUMN subaccount_code          VARCHAR(255),
    ADD COLUMN transaction_charge_kobo  BIGINT,
    ADD COLUMN estimated_fee_kobo       BIGINT,
    ADD COLUMN carry_over_kobo          BIGINT NOT NULL DEFAULT 0;

-- A split attempt must have all three split fields populated together (or none - the seed
-- for pre-Part-2 rows). This catches a partial write slipping through a code path that
-- forgets one of them.
ALTER TABLE payment_attempts
    ADD CONSTRAINT ck_payment_attempts_split_fields
        CHECK (
            (subaccount_code IS NULL
                AND transaction_charge_kobo IS NULL
                AND estimated_fee_kobo IS NULL)
            OR (subaccount_code IS NOT NULL
                AND transaction_charge_kobo IS NOT NULL
                AND estimated_fee_kobo IS NOT NULL
                AND transaction_charge_kobo >= 0
                AND estimated_fee_kobo >= 0)
        );

-- Carry-over is forward-only: a negative value would mean the vendor owes us less than
-- nothing, which is nonsense.
ALTER TABLE payment_attempts
    ADD CONSTRAINT ck_payment_attempts_carry_over_nonneg
        CHECK (carry_over_kobo >= 0);
