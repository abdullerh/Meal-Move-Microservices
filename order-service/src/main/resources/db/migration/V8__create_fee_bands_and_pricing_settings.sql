-- Delivery fee bands: a band's range is [min_km, max_km). The open-ended band (max_km IS NULL)
-- catches any distance at or above min_km. An order's delivery_fee is snapshotted at creation
-- so a later admin edit to a band does not change historical orders.
CREATE TABLE fee_bands (
    id      SMALLSERIAL  PRIMARY KEY,
    min_km  NUMERIC(6,3) NOT NULL CHECK (min_km >= 0),
    max_km  NUMERIC(6,3)          CHECK (max_km IS NULL OR max_km > min_km),
    fee     NUMERIC(12,2) NOT NULL CHECK (fee >= 0),
    version BIGINT NOT NULL DEFAULT 0
);
-- At most one open-ended band (the "over X km" tail). A partial unique index does this with
-- just the DDL - no trigger needed.
CREATE UNIQUE INDEX uq_fee_bands_open_ended ON fee_bands((max_km IS NULL)) WHERE max_km IS NULL;

INSERT INTO fee_bands (min_km, max_km, fee) VALUES
    (0.000, 1.000, 300),
    (1.000, 2.000, 400),
    (2.000, 3.500, 600),
    (3.500, NULL,  800);

-- Service fee is a percentage of the food subtotal, clamped between a minimum and maximum
-- (both in whole naira). Single row - admins edit the row, never add new ones.
CREATE TABLE pricing_settings (
    id                SMALLINT PRIMARY KEY CHECK (id = 1),
    service_fee_rate  NUMERIC(5,4)  NOT NULL CHECK (service_fee_rate >= 0 AND service_fee_rate <= 1),
    service_fee_min   NUMERIC(12,2) NOT NULL CHECK (service_fee_min >= 0),
    service_fee_max   NUMERIC(12,2) NOT NULL CHECK (service_fee_max >= service_fee_min),
    version           BIGINT NOT NULL DEFAULT 0,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO pricing_settings (id, service_fee_rate, service_fee_min, service_fee_max)
VALUES (1, 0.0500, 100, 500);
