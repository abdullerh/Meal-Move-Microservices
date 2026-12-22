-- Restaurants need their own coordinates so order-service can price delivery by haversine
-- distance to the chosen zone, and a packaging fee that is charged once per order. Latitude
-- and longitude stay nullable until the vendor sets them - orders from a restaurant without
-- coordinates fail with 409 RESTAURANT_LOCATION_MISSING, not a silent fallback.
ALTER TABLE restaurants
    ADD COLUMN latitude      NUMERIC(9,7)  CHECK (latitude  IS NULL OR latitude  BETWEEN -90  AND 90),
    ADD COLUMN longitude     NUMERIC(10,7) CHECK (longitude IS NULL OR longitude BETWEEN -180 AND 180),
    ADD COLUMN packaging_fee NUMERIC(12,2) NOT NULL DEFAULT 0 CHECK (packaging_fee >= 0);
