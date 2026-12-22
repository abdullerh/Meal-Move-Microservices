-- Directory synced from auth-server's user-registered event. Every row is one user and
-- the current contact details we would send to; replaced on each user-registered.
CREATE TABLE user_contacts (
    user_id     UUID PRIMARY KEY,
    full_name   VARCHAR(255),
    email       VARCHAR(320),
    phone       VARCHAR(32),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One row per logical notification the user receives. In-app items (GET /notifications)
-- come from here. `code_carrying` marks the notifications whose body must not survive
-- past delivery: they are excluded from the in-app list and their body is overwritten
-- with a redacted placeholder once every delivery for them has reached a terminal state.
CREATE TABLE notifications (
    id             UUID PRIMARY KEY,
    user_id        UUID NOT NULL,
    template       VARCHAR(64) NOT NULL,
    subject        VARCHAR(512) NOT NULL,
    body           TEXT NOT NULL,
    code_carrying  BOOLEAN NOT NULL DEFAULT FALSE,
    redacted       BOOLEAN NOT NULL DEFAULT FALSE,
    read_at        TIMESTAMPTZ,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_notifications_user_created ON notifications(user_id, created_at DESC);

-- One row per channel for each notification. The scheduler picks up PENDING/FAILED rows
-- whose next_attempt_at has arrived; a missing contact requeues the row without consuming
-- one of the 5 attempts (that's for real send failures, not for timing with the directory).
CREATE TABLE notification_deliveries (
    id               UUID PRIMARY KEY,
    notification_id  UUID NOT NULL REFERENCES notifications(id) ON DELETE CASCADE,
    channel          VARCHAR(16) NOT NULL,
    destination      VARCHAR(320),
    status           VARCHAR(16) NOT NULL,
    attempts         INT NOT NULL DEFAULT 0,
    last_error       TEXT,
    next_attempt_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at          TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_deliveries_ready ON notification_deliveries(next_attempt_at)
    WHERE status IN ('PENDING','FAILED') AND attempts < 5;

-- Consumer-side dedupe: envelope eventId is inserted in the same tx as the consumer's
-- state change. A duplicate delivery hits the PK and we no-op.
CREATE TABLE processed_events (
    event_id     UUID PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
