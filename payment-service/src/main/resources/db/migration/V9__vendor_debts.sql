-- Part 3 step c: the vendor-debt ledger. One row per refunded order, created at
-- `refund-requested` time (status AWAITING_REFUND). The debt flips to OPEN when
-- the refund reaches REFUNDED, or CANCELLED if the refund ends FAILED.
--
-- Columns:
--   original_kobo      - what the vendor owes in total for this refund.
--   outstanding_kobo   - still-unrecovered portion (decreases as later orders recover).
--   reserved_kobo      - amount pre-allocated by in-flight initialize calls; never
--                        exceeds outstanding_kobo (see step d's planner).
--   installment_index  - how many recovery slices have been applied; partial fits
--                        still advance the index.
--   speedup            - owner-chosen acceleration: NULL (default 30/30/30/10),
--                        HALF (50% per order), or FULL (100% per order).
--   reason             - mirrors refunds.reason (only the vendor-debt-creating three).
--
-- The unique index on refund_id enforces at-most-one-debt-per-refund, which is
-- the natural dedupe for the refund-requested listener (a replay hits this and
-- becomes a no-op).
CREATE TABLE vendor_debts (
    id                 UUID        PRIMARY KEY,
    restaurant_id      UUID        NOT NULL,
    order_id           UUID        NOT NULL,
    refund_id          UUID        NOT NULL REFERENCES refunds(id),
    original_kobo      BIGINT      NOT NULL CHECK (original_kobo > 0),
    outstanding_kobo   BIGINT      NOT NULL CHECK (outstanding_kobo >= 0),
    reserved_kobo      BIGINT      NOT NULL DEFAULT 0 CHECK (reserved_kobo >= 0),
    installment_index  SMALLINT    NOT NULL DEFAULT 0 CHECK (installment_index >= 0),
    speedup            VARCHAR(16),
    status             VARCHAR(24) NOT NULL,
    reason             VARCHAR(40) NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    finalized_at       TIMESTAMPTZ,
    version            BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_vendor_debt_refund UNIQUE (refund_id),
    CONSTRAINT ck_vendor_debt_status CHECK (
        status IN ('AWAITING_REFUND','OPEN','CLOSED','CANCELLED')
    ),
    CONSTRAINT ck_vendor_debt_reason CHECK (
        reason IN ('VENDOR_REJECTION','CUSTOMER_CANCEL_PLACED','LATE_PAYMENT')
    ),
    CONSTRAINT ck_vendor_debt_speedup CHECK (
        speedup IS NULL OR speedup IN ('HALF','FULL')
    ),
    CONSTRAINT ck_vendor_debt_reserved_le_outstanding CHECK (
        reserved_kobo <= outstanding_kobo
    ),
    CONSTRAINT ck_vendor_debt_finalized CHECK (
        (status IN ('CLOSED','CANCELLED') AND finalized_at IS NOT NULL)
     OR (status IN ('AWAITING_REFUND','OPEN') AND finalized_at IS NULL)
    )
);

-- Live debts are the ones the planner reads at every initialize. Partial index
-- keeps CLOSED/CANCELLED out, where the bulk of history will sit long-term.
CREATE INDEX ix_vendor_debts_rest_live ON vendor_debts (restaurant_id, created_at)
  WHERE status IN ('AWAITING_REFUND','OPEN');

-- Visibility endpoint: "what's open against this order?"
CREATE INDEX ix_vendor_debts_order ON vendor_debts (order_id);
