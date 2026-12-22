-- Vendors can pause for 15/30/60 minutes without flipping the "open" flag so AWAITING_PAYMENT
-- orders already placed can still complete, but no new orders are accepted in the meantime.
ALTER TABLE restaurants ADD COLUMN paused_until TIMESTAMPTZ;
