-- Payout accounts and the review workflow. Everything Paystack-facing lives in payment-service,
-- so these tables are here and not in vendor-service. Full account numbers are never stored.

CREATE TABLE restaurant_payout_accounts (
    id                UUID        PRIMARY KEY,
    restaurant_id     UUID        NOT NULL,
    owner_user_id     UUID        NOT NULL,
    bank_name         VARCHAR(100) NOT NULL,
    bank_code         VARCHAR(10)  NOT NULL,
    account_last4     CHAR(4)      NOT NULL,
    account_name      VARCHAR(200) NOT NULL,
    subaccount_code   VARCHAR(50)  NOT NULL,
    status            VARCHAR(30)  NOT NULL,
    is_primary        BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_payout_status CHECK (status IN ('ACTIVE','PENDING_ADMIN_REVIEW','REJECTED','REPLACED','REMOVED'))
);

-- At most one primary per restaurant.
CREATE UNIQUE INDEX ux_payout_primary_per_restaurant
    ON restaurant_payout_accounts (restaurant_id) WHERE is_primary = TRUE;

-- Find a restaurant's live accounts quickly; used by the cap recount and by initialize.
CREATE INDEX ix_payout_accounts_live
    ON restaurant_payout_accounts (restaurant_id, status);

CREATE TABLE payout_change_requests (
    id                   UUID        PRIMARY KEY,
    restaurant_id        UUID        NOT NULL,
    account_id           UUID        NOT NULL REFERENCES restaurant_payout_accounts(id),
    kind                 VARCHAR(30) NOT NULL,
    code_hash            CHAR(64)    NOT NULL,
    attempts_remaining   SMALLINT    NOT NULL DEFAULT 5,
    status               VARCHAR(20) NOT NULL,
    requested_by         UUID        NOT NULL,
    expires_at           TIMESTAMPTZ NOT NULL,
    approved_by          UUID,
    call_note            TEXT,
    decided_at           TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_change_request_kind   CHECK (kind IN ('NAME_MISMATCH','REPLACEMENT','REMOVAL')),
    CONSTRAINT ck_change_request_status CHECK (status IN ('OPEN','APPROVED','REJECTED','EXPIRED','CONSUMED'))
);

CREATE INDEX ix_payout_change_requests_open
    ON payout_change_requests (restaurant_id, status);

-- One row per restaurant, used only as a lock target for the submit-and-recount flow.
-- Inserted lazily with ON CONFLICT DO NOTHING; the row itself carries no data.
CREATE TABLE restaurant_payout_locks (
    restaurant_id UUID PRIMARY KEY,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
