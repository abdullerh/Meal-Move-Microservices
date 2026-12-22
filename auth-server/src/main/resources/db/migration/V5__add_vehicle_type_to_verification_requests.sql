ALTER TABLE verification_requests ADD COLUMN vehicle_type VARCHAR(15);

ALTER TABLE verification_requests
    ADD CONSTRAINT ck_vr_vehicle_type
        CHECK (vehicle_type IS NULL OR vehicle_type IN ('BICYCLE', 'MOTORCYCLE', 'TRICYCLE', 'CAR'));

-- Backfill any pre-existing RIDER applications before the next constraint can validate them.
-- Picking BICYCLE as the safe default since it needs no licence either way.
UPDATE verification_requests SET vehicle_type = 'BICYCLE'
WHERE role_name = 'RIDER' AND vehicle_type IS NULL;

ALTER TABLE verification_requests
    ADD CONSTRAINT ck_vr_vehicle_type_matches_role
        CHECK ((role_name = 'RIDER' AND vehicle_type IS NOT NULL)
            OR (role_name = 'VENDOR' AND vehicle_type IS NULL));