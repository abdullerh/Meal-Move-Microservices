-- V3 and V4 used CHAR(n) for three fixed-width hash and last-4 fields, but every JPA
-- entity declares them as `@Column(length = n)` which Hibernate maps to VARCHAR(n). With
-- `ddl-auto: validate`, payment-service refuses to start - CHAR (bpchar) does not match
-- VARCHAR. CHAR also right-pads every write to the full length, which is not what the
-- code wants (we hash into fixed-length hex and compare with .equals, not a trimmed
-- string). This migration converts the three columns to VARCHAR(n) in place.
--
-- In fresh deploys V7 runs right after V3/V4 against empty tables, so it is trivially
-- cheap. In an environment where V3/V4 already landed (dev only, pre-launch) each ALTER
-- rewrites the small amount of data stored so far. The columns' data is already ASCII
-- hex and digits, so no re-encoding is needed.

ALTER TABLE restaurant_payout_accounts
    ALTER COLUMN account_last4 TYPE VARCHAR(4);

ALTER TABLE payout_confirmations
    ALTER COLUMN code_hash TYPE VARCHAR(64);

ALTER TABLE payout_hold_cancel_tokens
    ALTER COLUMN token_hash TYPE VARCHAR(64);
