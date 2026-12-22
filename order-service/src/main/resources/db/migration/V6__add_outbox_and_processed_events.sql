-- Transactional outbox: domain events are written here in the same tx as the state change
-- they report, then a relay pushes them to Kafka. Guarantees we never emit an event whose
-- DB change was rolled back, and never drop one whose DB change committed.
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

-- Relay only cares about the unpublished slice, in insertion order.
CREATE INDEX ix_outbox_unpublished_id ON outbox_events (id) WHERE published_at IS NULL;

-- Consumer-side dedupe: event_id goes in here in the same tx as the state change the
-- consumer applied. A duplicate delivery hits the PK and we short-circuit.
CREATE TABLE processed_events (
    event_id     UUID        NOT NULL PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
