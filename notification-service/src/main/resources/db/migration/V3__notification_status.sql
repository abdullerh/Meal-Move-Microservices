-- Add a status column so the template renderer can persist "this notification failed to
-- render" as a terminal state. FAILED_TEMPLATE rows carry a generic subject + body and have
-- no delivery children; existing rows default to OK.

ALTER TABLE notifications
    ADD COLUMN status VARCHAR(30) NOT NULL DEFAULT 'OK';

ALTER TABLE notifications
    ADD CONSTRAINT ck_notifications_status
    CHECK (status IN ('OK', 'FAILED_TEMPLATE'));
