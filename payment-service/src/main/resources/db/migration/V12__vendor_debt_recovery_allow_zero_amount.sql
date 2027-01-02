-- Part 3 step e: a late success on a debt that later orders have already swept
-- closes the recovery row with 0 kobo actually collected (and alerts an admin for
-- the excess). V10's amount_kobo > 0 blocks that, so relax it to >= 0. The row's
-- status and finalized_at constraints still prevent a RESERVED row from sitting at
-- 0 kobo - only terminal RECOVERED rows can carry 0.
--
-- V10 wrote the check inline, so Postgres named it automatically. Drop by its
-- generated name via a DO block so the migration survives a rename. Add the new
-- check with a stable explicit name so future migrations don't need this dance.
DO $$
DECLARE
    c text;
BEGIN
    SELECT conname INTO c
    FROM pg_constraint
    WHERE conrelid = 'vendor_debt_recoveries'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) = 'CHECK ((amount_kobo > 0))';
    IF c IS NOT NULL THEN
        EXECUTE format('ALTER TABLE vendor_debt_recoveries DROP CONSTRAINT %I', c);
    END IF;
END $$;

ALTER TABLE vendor_debt_recoveries
    ADD CONSTRAINT ck_vdr_amount_nonnegative CHECK (amount_kobo >= 0);
