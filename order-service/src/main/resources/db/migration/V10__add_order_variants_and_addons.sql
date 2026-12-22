-- Variant snapshot on order_items (nullable; pre-existing rows have no variant).
ALTER TABLE order_items
    ADD COLUMN variant_id   UUID,
    ADD COLUMN variant_name VARCHAR(50);

-- Chosen add-ons, snapshotted at order time so later menu edits never rewrite receipts.
-- price is the delta that applied at purchase; the sum of these is already baked into
-- order_items.unit_price, so this table is for display/audit, not re-pricing.
CREATE TABLE order_item_addons (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_item_id UUID          NOT NULL REFERENCES order_items(id) ON DELETE CASCADE,
    addon_id      UUID          NOT NULL,
    name          VARCHAR(100)  NOT NULL,
    price         NUMERIC(10,2) NOT NULL,
    CONSTRAINT ck_order_item_addon_price CHECK (price >= 0)
);

CREATE INDEX ix_order_item_addons_item ON order_item_addons (order_item_id);
