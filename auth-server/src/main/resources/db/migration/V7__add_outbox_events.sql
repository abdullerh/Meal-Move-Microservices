-- Transactional outbox: domain events are written here in the same tx as the state change
-- they report, then a relay pushes them to Kafka. See order-service's V6 for the full
-- rationale; auth-server has no consumers yet, so it gets no processed_events table.
CREATE TABLE outbox_events (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id       UUID        NOT NULL UNIQUE,
    aggregate_type VARCHAR(50) NOT NULL,
    aggregate_id   VARCHAR(100) NOT NULL,
    event_type     VARCHAR(100) NOT NULL,
    topic          VARCHAR(100) NOT NULL,
    payload        JSONB       NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ,
    attempts       INT         NOT NULL DEFAULT 0,
    last_error     TEXT
);

CREATE INDEX ix_outbox_unpublished_id ON outbox_events (id) WHERE published_at IS NULL;
