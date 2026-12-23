-- Payment-service Part 1 schema: one attempt per (order, attemptNo), a processed-webhooks
-- table keyed by Paystack's event+id tuple, and the standard transactional outbox used
-- by every service in this repo.

CREATE TABLE payment_attempts (
    id                   UUID        PRIMARY KEY,
    order_id             UUID        NOT NULL,
    customer_id          UUID        NOT NULL,
    attempt_no           INT         NOT NULL,
    reference            TEXT        NOT NULL UNIQUE,
    amount_kobo          BIGINT      NOT NULL,
    currency             TEXT        NOT NULL DEFAULT 'NGN',
    access_code          TEXT,
    authorization_url    TEXT,
    status               TEXT        NOT NULL,
    paystack_fee_kobo    BIGINT,
    failure_code         TEXT,
    failure_message      TEXT,
    initialized_at       TIMESTAMPTZ NOT NULL,
    finalized_at         TIMESTAMPTZ,
    needs_refund         BOOLEAN     NOT NULL DEFAULT FALSE,
    version              BIGINT      NOT NULL DEFAULT 0,
    UNIQUE (order_id, attempt_no)
);
-- At most one SUCCESS per order. A second success triggers the double-charge refund flow.
CREATE UNIQUE INDEX ux_payment_attempts_one_success_per_order
    ON payment_attempts (order_id) WHERE status = 'SUCCESS';
CREATE INDEX ix_payment_attempts_pending
    ON payment_attempts (status, initialized_at) WHERE status = 'PENDING';

-- Paystack's webhook payload has no top-level id; the stable identifier is (event, data.id).
-- We fall back to (event, 'ref:' + data.reference) when data.id is unexpectedly missing.
CREATE TABLE processed_webhooks (
    dedupe_key   TEXT        PRIMARY KEY,
    received_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Standard envelope-ready outbox, same shape as auth-server and the other services.
CREATE TABLE outbox_events (
    id              BIGSERIAL   PRIMARY KEY,
    event_id        UUID        NOT NULL UNIQUE,
    aggregate_type  VARCHAR(50) NOT NULL,
    aggregate_id    VARCHAR(100) NOT NULL,
    event_type      VARCHAR(100) NOT NULL,
    topic           VARCHAR(100) NOT NULL,
    payload         JSONB       NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at    TIMESTAMPTZ,
    attempts        INT         NOT NULL DEFAULT 0,
    last_error      TEXT,
    traceparent     VARCHAR(55)
);
CREATE INDEX ix_outbox_events_unpublished ON outbox_events (id) WHERE published_at IS NULL;
