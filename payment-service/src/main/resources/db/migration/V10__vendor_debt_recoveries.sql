-- Part 3 step c: per-order recovery ledger. One row every time an initialize
-- plans to pull a slice of a vendor debt onto that order.
--
-- Lifecycle (driven by steps d + e; step c only ships the schema):
--   RESERVED  - planner wrote the row at initialize, under a per-restaurant lock,
--               so the next initialize sees reserved_kobo and plans against the
--               remaining outstanding.
--   RECOVERED - the attempt reached SUCCESS; the recovery stands, debt stays
--               decremented.
--   RELEASED  - the attempt was ABANDONED / FAILED / init failed; the reserved
--               amount is returned to the debt's outstanding balance.
--   REVERSED  - the attempt was refunded. Previously-recovered amounts are
--               added back to the debt's outstanding balance (and the debt may
--               reopen from CLOSED).
--
-- The (vendor_debt_id, payment_attempt_id) unique constraint keeps the planner
-- idempotent: reusing a PENDING attempt never writes a second row for the same
-- debt.
CREATE TABLE vendor_debt_recoveries (
    id                 UUID        PRIMARY KEY,
    vendor_debt_id     UUID        NOT NULL REFERENCES vendor_debts(id),
    payment_attempt_id UUID        NOT NULL REFERENCES payment_attempts(id),
    amount_kobo        BIGINT      NOT NULL CHECK (amount_kobo > 0),
    installment_index  SMALLINT    NOT NULL CHECK (installment_index >= 0),
    status             VARCHAR(24) NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    finalized_at       TIMESTAMPTZ,
    version            BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_vdr_debt_attempt UNIQUE (vendor_debt_id, payment_attempt_id),
    CONSTRAINT ck_vdr_status CHECK (
        status IN ('RESERVED','RECOVERED','RELEASED','REVERSED')
    ),
    CONSTRAINT ck_vdr_finalized CHECK (
        (status IN ('RECOVERED','RELEASED','REVERSED') AND finalized_at IS NOT NULL)
     OR (status = 'RESERVED' AND finalized_at IS NULL)
    )
);

-- The planner reads only live (RESERVED + RECOVERED) rows to compute how much
-- of a debt is still available to recover on the next order.
CREATE INDEX ix_vdr_debt_live ON vendor_debt_recoveries (vendor_debt_id)
  WHERE status IN ('RESERVED','RECOVERED');

CREATE INDEX ix_vdr_attempt ON vendor_debt_recoveries (payment_attempt_id);
