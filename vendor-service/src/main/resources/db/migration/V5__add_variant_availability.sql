-- Per-variant availability. Pre-existing variants are assumed available so nothing changes
-- for restaurants that have never touched the new toggle.
ALTER TABLE menu_item_variants
    ADD COLUMN is_available BOOLEAN NOT NULL DEFAULT true;
