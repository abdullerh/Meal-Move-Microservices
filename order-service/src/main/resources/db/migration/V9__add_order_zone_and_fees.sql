-- Orders now carry a delivery zone, a snapshotted name of that zone, the haversine distance
-- from the restaurant, and the broken-out fees. Existing rows have no zone or fees, so every
-- new column stays nullable in the database; order-service makes them required in Java for
-- new orders, which keeps old orders intact without a risky backfill.
ALTER TABLE orders
    ADD COLUMN zone_code             SMALLINT      REFERENCES zones(code),
    ADD COLUMN zone_name             VARCHAR(200),
    ADD COLUMN distance_km           NUMERIC(6,3),
    -- delivery_fee already exists from V1 - no change
    ADD COLUMN delivery_fee_discount NUMERIC(12,2) NOT NULL DEFAULT 0,
    ADD COLUMN service_fee           NUMERIC(12,2),
    ADD COLUMN packaging_fee         NUMERIC(12,2),
    ADD COLUMN customer_latitude     NUMERIC(9,7)  CHECK (customer_latitude  IS NULL OR customer_latitude  BETWEEN -90  AND 90),
    ADD COLUMN customer_longitude    NUMERIC(10,7) CHECK (customer_longitude IS NULL OR customer_longitude BETWEEN -180 AND 180);
