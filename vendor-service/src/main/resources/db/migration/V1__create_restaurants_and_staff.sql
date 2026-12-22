CREATE TABLE restaurants (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(150) NOT NULL,
    description VARCHAR(1000),
    address     VARCHAR(300) NOT NULL,
    phone       VARCHAR(20)  NOT NULL,
    is_open     BOOLEAN      NOT NULL DEFAULT false,   -- manual toggle; the vendor controls this directly
    created_by  UUID         NOT NULL,                 -- user_id of the VENDOR who created it
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version     BIGINT       NOT NULL DEFAULT 0
);

CREATE TABLE restaurant_staff (
    restaurant_id UUID        NOT NULL REFERENCES restaurants (id),
    user_id       UUID        NOT NULL,
    staff_role    VARCHAR(10) NOT NULL,
    added_by      UUID,                      -- NULL for the restaurant's first OWNER (self-added at creation)
    added_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (restaurant_id, user_id),
    CONSTRAINT ck_staff_role CHECK (staff_role IN ('OWNER', 'MANAGER', 'STAFF'))
);

CREATE INDEX ix_restaurant_staff_user ON restaurant_staff (user_id);

-- One row per user Auth has approved as VENDOR. Synced from Auth's UserRoleChanged Kafka event;
-- never written to directly from a client request. Used only to show the BASIC/STANDARD trust
-- badge - it does not gate anything (per the "badge, not a cap" decision).
CREATE TABLE vendor_profiles (
    user_id     UUID PRIMARY KEY,
    trust_level VARCHAR(10) NOT NULL,
    granted_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_vp_trust_level CHECK (trust_level IN ('BASIC', 'STANDARD'))
);
