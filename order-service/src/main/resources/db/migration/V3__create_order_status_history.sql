-- Append-only record of every status change, used for the staff-visible history endpoint.
-- Mirrors the pattern in auth-server's role_audit_log.
CREATE TABLE order_status_history (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id        UUID        NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    from_status     VARCHAR(30),
    to_status       VARCHAR(30) NOT NULL,
    changed_by      UUID,
    changed_by_role VARCHAR(20) NOT NULL,
    reason          VARCHAR(500),
    changed_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_order_status_history_role
        CHECK (changed_by_role IN ('CUSTOMER', 'VENDOR', 'SUPERADMIN', 'SYSTEM'))
);
CREATE INDEX ix_order_status_history_order_time ON order_status_history (order_id, changed_at DESC);

CREATE FUNCTION forbid_order_status_history_modification() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_order_status_history_append_only
    BEFORE UPDATE OR DELETE ON order_status_history
    FOR EACH ROW EXECUTE FUNCTION forbid_order_status_history_modification();
