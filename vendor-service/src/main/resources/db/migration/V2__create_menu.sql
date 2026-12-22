CREATE TABLE menu_categories (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id UUID         NOT NULL REFERENCES restaurants (id),
    name          VARCHAR(100) NOT NULL,
    display_order INT          NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX ix_menu_categories_restaurant ON menu_categories (restaurant_id, display_order);

CREATE TABLE menu_items (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id UUID          NOT NULL REFERENCES restaurants (id),
    category_id   UUID          NOT NULL REFERENCES menu_categories (id),
    name          VARCHAR(150)  NOT NULL,
    description   VARCHAR(1000),
    base_price    NUMERIC(10,2) NOT NULL,   -- used directly when the item has no variants
    is_available  BOOLEAN       NOT NULL DEFAULT true,
    display_order INT           NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version       BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ck_menu_item_price CHECK (base_price >= 0)
);

CREATE INDEX ix_menu_items_restaurant ON menu_items (restaurant_id);
CREATE INDEX ix_menu_items_category ON menu_items (category_id);

-- e.g. Small/Medium/Large. price is ABSOLUTE and replaces base_price once the item has any variants.
CREATE TABLE menu_item_variants (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    menu_item_id  UUID         NOT NULL REFERENCES menu_items (id),
    name          VARCHAR(50)  NOT NULL,
    price         NUMERIC(10,2) NOT NULL,
    is_default    BOOLEAN      NOT NULL DEFAULT false,
    display_order INT          NOT NULL DEFAULT 0,
    CONSTRAINT ck_variant_price CHECK (price >= 0),
    CONSTRAINT ux_variant_name UNIQUE (menu_item_id, name)
);

CREATE INDEX ix_variants_item ON menu_item_variants (menu_item_id);

-- e.g. "Toppings" (min 0, max 3) or "Choice of sauce" (min 1, max 1 = required single choice)
CREATE TABLE addon_groups (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    menu_item_id  UUID         NOT NULL REFERENCES menu_items (id),
    name          VARCHAR(100) NOT NULL,
    min_select    INT          NOT NULL DEFAULT 0,
    max_select    INT          NOT NULL,
    display_order INT          NOT NULL DEFAULT 0,
    CONSTRAINT ck_addon_group_select CHECK (min_select >= 0 AND max_select >= min_select)
);

CREATE INDEX ix_addon_groups_item ON addon_groups (menu_item_id);

CREATE TABLE addons (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    addon_group_id UUID          NOT NULL REFERENCES addon_groups (id),
    name           VARCHAR(100)  NOT NULL,
    price_delta    NUMERIC(10,2) NOT NULL DEFAULT 0,
    is_available   BOOLEAN       NOT NULL DEFAULT true,
    display_order  INT           NOT NULL DEFAULT 0,
    CONSTRAINT ck_addon_price CHECK (price_delta >= 0)
);

CREATE INDEX ix_addons_group ON addons (addon_group_id);
