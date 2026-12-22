-- Persist the originating W3C traceparent on each outbox row. The relay sends later on a
-- scheduler thread with no active trace; recovering the stored traceparent lets us continue
-- the same trace across threads so consumer logs show the original request's traceId.
-- W3C spec: "00-" + 32 hex (traceId) + "-" + 16 hex (spanId) + "-01" = 55 chars.
ALTER TABLE outbox_events
    ADD COLUMN traceparent VARCHAR(55);
