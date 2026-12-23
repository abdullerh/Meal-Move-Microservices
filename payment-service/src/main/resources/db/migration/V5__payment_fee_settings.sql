-- Paystack split-fee parameters, admin-editable. One row per change (append-only history);
-- the live settings are the row with the greatest effective_from <= now(). GET /current and
-- GET /history read from this table; PATCH inserts a new row, never updates an old one.
--
-- Guardrails (CHECKs below) keep a careless SUPERADMIN from setting a fee that would
-- quietly ruin the vendor's take: percent capped at 5% (500 bps), flat capped at ₦500
-- (50,000 kobo), total fee capped at ₦5,000 (500,000 kobo), and the cap cannot sit below
-- the flat fee (otherwise the cap would quietly override every order below the waive
-- threshold). Bean validation on the DTO mirrors these so the 400 fires early.
--
-- Seed row reflects Paystack's commercial rates for Nigerian cards in late 2026:
-- 1.5% + ₦100 flat, flat waived below ₦2,500, total fee capped at ₦2,000. The vendor loses
-- exactly half this estimate on every order (see docs/payment-service-plan.md Part 2).

CREATE TABLE payment_fee_settings (
    id                        UUID PRIMARY KEY,
    percent_bps               INT      NOT NULL CHECK (percent_bps BETWEEN 0 AND 500),
    flat_fee_kobo             BIGINT   NOT NULL CHECK (flat_fee_kobo BETWEEN 0 AND 50000),
    waive_flat_below_kobo     BIGINT   NOT NULL CHECK (waive_flat_below_kobo >= 0),
    cap_fee_kobo              BIGINT   NOT NULL CHECK (cap_fee_kobo BETWEEN 1 AND 500000),
    -- Short note from the SUPERADMIN explaining the change; shown in history. Null only on
    -- the seed row (which has no created_by either).
    reason                    TEXT,
    effective_from            TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by                UUID,
    created_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_payment_fee_cap_ge_flat
        CHECK (cap_fee_kobo >= flat_fee_kobo),
    -- A row with an admin must carry a non-blank reason ≤300 chars; the seed row has neither.
    CONSTRAINT ck_payment_fee_patch_has_reason
        CHECK (
            (created_by IS NULL AND reason IS NULL)
            OR (created_by IS NOT NULL
                AND reason IS NOT NULL
                AND length(btrim(reason)) BETWEEN 1 AND 300)
        )
);

CREATE INDEX ix_payment_fee_settings_effective
    ON payment_fee_settings (effective_from DESC);

INSERT INTO payment_fee_settings
    (id, percent_bps, flat_fee_kobo, waive_flat_below_kobo, cap_fee_kobo)
VALUES
    ('00000000-0000-0000-0000-000000000001',
     150,       -- 1.5%
     10000,     -- ₦100 in kobo
     250000,    -- ₦2,500 in kobo
     200000);   -- ₦2,000 in kobo
