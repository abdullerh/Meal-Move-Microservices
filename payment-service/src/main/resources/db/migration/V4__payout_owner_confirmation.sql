-- Reshape payout state for the owner-SMS-self-confirm + 24h-hold design.
-- V3 is applied in dev; V3's tables hold no production data since payment-service hasn't
-- shipped, so this migration drops payout_change_requests, rewrites the account status
-- CHECK constraint, and adds the columns needed for confirmation + hold + replacement.

-- 1) Drop the old admin-code review table. Its rows were name-mismatch reviews keyed by
-- a 6-digit code typed into the admin panel; that mechanism is gone.
DROP TABLE IF EXISTS payout_change_requests;

-- 2) Replace the status CHECK with the nine-state model.
ALTER TABLE restaurant_payout_accounts DROP CONSTRAINT ck_payout_status;
ALTER TABLE restaurant_payout_accounts ADD CONSTRAINT ck_payout_status CHECK (status IN (
    'PENDING_OWNER_CONFIRMATION',
    'PENDING_ADMIN_REVIEW',
    'PENDING_ACTIVATION',
    'ACTIVE',
    'PENDING_REMOVAL',
    'REMOVED',
    'REJECTED',
    'CANCELLED',
    'REPLACED'
));

-- 3) New columns on the account row.
ALTER TABLE restaurant_payout_accounts
    ADD COLUMN owner_submitted_reason TEXT,
    ADD COLUMN confirmed_at           TIMESTAMPTZ,
    ADD COLUMN hold_until             TIMESTAMPTZ,
    ADD COLUMN replaces_account_id    UUID REFERENCES restaurant_payout_accounts(id);

-- A replacement row points at exactly one ACTIVE sibling in the same restaurant; the
-- "same restaurant" invariant is enforced in service code (cheaper than a cross-row CHECK).

-- Find rows whose hold has elapsed, and stale PENDING_OWNER_CONFIRMATION rows past their
-- 24-hour auto-reject cutoff.
CREATE INDEX ix_payout_accounts_hold_until
    ON restaurant_payout_accounts (status, hold_until);
CREATE INDEX ix_payout_accounts_submitted
    ON restaurant_payout_accounts (status, created_at);

-- 4) Owner-SMS confirmation table. One OPEN row per account at a time (enforced by the
-- partial unique index). Admin never touches this table.
CREATE TABLE payout_confirmations (
    id                   UUID        PRIMARY KEY,
    account_id           UUID        NOT NULL REFERENCES restaurant_payout_accounts(id),
    kind                 VARCHAR(20) NOT NULL,
    code_hash            CHAR(64)    NOT NULL,
    attempts_remaining   SMALLINT    NOT NULL,
    resends_used         SMALLINT    NOT NULL DEFAULT 0,
    status               VARCHAR(20) NOT NULL,
    expires_at           TIMESTAMPTZ NOT NULL,
    decided_at           TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_confirmation_kind   CHECK (kind IN ('ADD','REMOVAL')),
    CONSTRAINT ck_confirmation_status CHECK (status IN ('OPEN','CONSUMED','EXPIRED','REJECTED','CANCELLED'))
);

CREATE UNIQUE INDEX ux_payout_confirmations_open
    ON payout_confirmations (account_id) WHERE status = 'OPEN';

-- 5) Admin review table. Opened only after an owner SMS-confirms a mismatch. No code here.
CREATE TABLE payout_admin_reviews (
    id              UUID        PRIMARY KEY,
    account_id      UUID        NOT NULL REFERENCES restaurant_payout_accounts(id),
    owner_reason    TEXT        NOT NULL,
    status          VARCHAR(20) NOT NULL,
    call_note       TEXT,
    decided_by      UUID,
    decided_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_admin_review_status CHECK (status IN ('OPEN','APPROVED','REJECTED'))
);

CREATE INDEX ix_payout_admin_reviews_open
    ON payout_admin_reviews (status, created_at);

-- 6) Cancel-hold tokens. The SMS/email link that lets a user cancel a hold without
-- logging in. Stored as SHA-256 of the raw token; expires when the hold ends.
CREATE TABLE payout_hold_cancel_tokens (
    account_id   UUID        PRIMARY KEY REFERENCES restaurant_payout_accounts(id),
    token_hash   CHAR(64)    NOT NULL,
    expires_at   TIMESTAMPTZ NOT NULL,
    consumed_at  TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
