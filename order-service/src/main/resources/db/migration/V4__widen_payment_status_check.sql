-- Widen the payment_status CHECK to include FORFEITED, used when a customer confirms
-- cancellation of an ACCEPTED order and forfeits their payment. The inline CHECK added
-- in V2 was auto-named orders_payment_status_check by Postgres; drop and re-add.
ALTER TABLE orders
    DROP CONSTRAINT orders_payment_status_check;

ALTER TABLE orders
    ADD CONSTRAINT orders_payment_status_check
        CHECK (payment_status IN ('UNPAID', 'PAID', 'FAILED', 'REFUND_PENDING', 'REFUNDED', 'FORFEITED'));
