-- Orders now start in AWAITING_PAYMENT and move to PLACED only after payment-service confirms.
-- payment_status is order-service's local read model; payment-service owns the truth.
ALTER TABLE orders
    ADD COLUMN payment_status VARCHAR(20) NOT NULL DEFAULT 'UNPAID'
        CHECK (payment_status IN ('UNPAID', 'PAID', 'FAILED', 'REFUND_PENDING', 'REFUNDED'));

-- V1 did not constrain status with a CHECK, so nothing to widen. Adding one now so the new
-- AWAITING_PAYMENT value and the existing set are the only ones the DB will accept.
ALTER TABLE orders
    ADD CONSTRAINT orders_status_check
        CHECK (status IN ('AWAITING_PAYMENT', 'PLACED', 'ACCEPTED', 'PREPARING',
                          'READY_FOR_PICKUP', 'PICKED_UP', 'DELIVERED', 'CANCELLED', 'REJECTED'));

CREATE INDEX idx_orders_awaiting_payment_created
    ON orders (created_at)
    WHERE status = 'AWAITING_PAYMENT';
