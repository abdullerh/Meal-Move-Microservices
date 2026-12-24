-- Cached mirror of payment-service's payout-ready state per restaurant. One row per
-- restaurant, upserted by the payout-ready-changed Kafka consumer. createOrder reads this
-- row and refuses with 409 RESTAURANT_PAYOUT_NOT_READY when `ready=false` or no row exists.
--
-- A missing row counts as "not ready" on purpose: it means payment-service has never told
-- us anything about this restaurant, which usually means no ACTIVE primary payout account
-- has been confirmed yet. The consumer handles the first-event case by inserting a row.
--
-- occurred_at is the source event's clock. The consumer ignores any event older than the
-- cached one, so out-of-order delivery (possible on Kafka re-balances) doesn't flip a
-- recently-ready restaurant back to not-ready.

CREATE TABLE restaurant_payment_readiness (
    restaurant_id  UUID        PRIMARY KEY,
    ready          BOOLEAN     NOT NULL,
    occurred_at    TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
