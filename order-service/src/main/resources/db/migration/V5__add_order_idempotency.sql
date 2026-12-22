-- Make POST /api/v1/orders idempotent per customer + key. The hash is SHA-256 (hex) of the
-- raw request body, so a retry with the same key must carry the same payload or we reject it.
ALTER TABLE orders
    ADD COLUMN idempotency_key UUID,
    ADD COLUMN request_hash    VARCHAR(64);

-- Backfill existing rows so the NOT NULL + UNIQUE below can be enforced. The key is random
-- per row (keeps uniqueness per customer); the hash is a deterministic non-matching sentinel
-- derived from the order id so no future real request can collide with it.
UPDATE orders
SET idempotency_key = gen_random_uuid(),
    request_hash    = encode(sha256(id::text::bytea), 'hex')
WHERE idempotency_key IS NULL;

ALTER TABLE orders
    ALTER COLUMN idempotency_key SET NOT NULL,
    ALTER COLUMN request_hash    SET NOT NULL;

ALTER TABLE orders
    ADD CONSTRAINT uq_orders_customer_idempotency_key UNIQUE (customer_id, idempotency_key);
