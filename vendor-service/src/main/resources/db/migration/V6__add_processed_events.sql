-- Consumer-side dedupe: eventId from a Kafka envelope is inserted here in the same tx as
-- the vendor_profiles change it caused. A duplicate delivery hits the PK and the listener
-- short-circuits, so the outbox's at-least-once semantics become effectively exactly-once
-- for our state changes.
CREATE TABLE processed_events (
    event_id     UUID        NOT NULL PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
