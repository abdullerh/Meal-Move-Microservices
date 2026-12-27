-- Part 3 step a. One row per refund attempt for a payment_attempt. Whole-order refunds
-- only, enforced by the unique constraint on payment_attempt_id; a partial refund would
-- need its own schema change later.
--
-- Status machine:
--   REFUND_PENDING    -> (Paystack call pending or 5xx/I/O retry queued)
--   REFUND_PROCESSING -> (Paystack accepted, awaiting refund.processed webhook)
--   REFUNDED          -> terminal success
--   FAILED            -> terminal failure (hard 4xx other than already-refunded, or 5 retries exhausted, or refund.failed)
--   ON_HOLD           -> payment-service won't call Paystack (verification mismatch); needs admin
CREATE TABLE refunds (
    id                     UUID            PRIMARY KEY,
    payment_attempt_id     UUID            NOT NULL REFERENCES payment_attempts(id),
    amount_kobo            BIGINT          NOT NULL CHECK (amount_kobo > 0),
    reason                 VARCHAR(40)     NOT NULL,
    status                 VARCHAR(20)     NOT NULL,
    paystack_refund_id     VARCHAR(100),
    adopted                BOOLEAN         NOT NULL DEFAULT FALSE,
    attempt_count          SMALLINT        NOT NULL DEFAULT 0,
    next_retry_at          TIMESTAMPTZ,
    failure_code           VARCHAR(100),
    failure_message        TEXT,
    last_alerted_at        TIMESTAMPTZ,
    created_at             TIMESTAMPTZ     NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ     NOT NULL DEFAULT now(),
    finalized_at           TIMESTAMPTZ,
    version                BIGINT          NOT NULL DEFAULT 0,

    CONSTRAINT uq_refunds_attempt UNIQUE (payment_attempt_id),
    CONSTRAINT ck_refunds_reason  CHECK (reason IN (
        'VENDOR_REJECTION', 'CUSTOMER_CANCEL_PLACED', 'LATE_PAYMENT',
        'DOUBLE_CHARGE', 'MISMATCH'
    )),
    CONSTRAINT ck_refunds_status  CHECK (status IN (
        'REFUND_PENDING', 'REFUND_PROCESSING', 'REFUNDED', 'FAILED', 'ON_HOLD'
    )),
    -- REFUNDED/FAILED must have finalized_at set; non-terminal states must not.
    CONSTRAINT ck_refunds_finalized CHECK (
        (status IN ('REFUNDED', 'FAILED') AND finalized_at IS NOT NULL) OR
        (status NOT IN ('REFUNDED', 'FAILED') AND finalized_at IS NULL)
    )
);

-- The backup scan picks up pending refunds whose next_retry_at has elapsed.
CREATE INDEX ix_refunds_pending_retry
    ON refunds (next_retry_at)
    WHERE status = 'REFUND_PENDING';

-- The admin view listing live refunds + ON_HOLD hits this index.
CREATE INDEX ix_refunds_live_status
    ON refunds (status, created_at DESC)
    WHERE status IN ('REFUND_PENDING', 'REFUND_PROCESSING', 'ON_HOLD');
