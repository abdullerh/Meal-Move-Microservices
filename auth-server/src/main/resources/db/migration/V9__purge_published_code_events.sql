-- Code-carrying event rows are now deleted on successful send (see OutboxRelay). This
-- purges the pre-change leftovers: rows whose published_at was already stamped before
-- the delete-on-send rule shipped. Only VerificationCodeRequestedEvent is purged here;
-- unpublished rows and other event types are untouched.
DELETE FROM outbox_events
 WHERE event_type = 'VerificationCodeRequestedEvent'
   AND published_at IS NOT NULL;
