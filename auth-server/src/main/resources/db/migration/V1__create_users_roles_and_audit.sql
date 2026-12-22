-- V1__create_users_roles_and_audit.sql
CREATE TABLE roles (
                       name VARCHAR(30) PRIMARY KEY
);
INSERT INTO roles (name) VALUES ('CUSTOMER'), ('VENDOR'), ('RIDER'), ('ADMIN');

CREATE TABLE users (
                       id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                       email                 VARCHAR(254) NOT NULL,
                       phone                 VARCHAR(20)  NOT NULL,
                       password_hash         VARCHAR(255) NOT NULL,
                       full_name             VARCHAR(150) NOT NULL,
                       status                VARCHAR(25)  NOT NULL DEFAULT 'PENDING_VERIFICATION',
                       email_verified_at     TIMESTAMPTZ,
                       phone_verified_at     TIMESTAMPTZ,
                       failed_login_attempts INT          NOT NULL DEFAULT 0,
                       locked_until          TIMESTAMPTZ,
                       last_login_at         TIMESTAMPTZ,
                       suspended_at          TIMESTAMPTZ,
                       suspension_reason     VARCHAR(500),
                       created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
                       updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
                       version               BIGINT       NOT NULL DEFAULT 0,
                       CONSTRAINT ck_users_status CHECK (status IN ('PENDING_VERIFICATION', 'ACTIVE', 'SUSPENDED')),
                       CONSTRAINT ck_users_failed_attempts CHECK (failed_login_attempts >= 0)
);
CREATE UNIQUE INDEX ux_users_email_lower ON users (lower(email));
CREATE UNIQUE INDEX ux_users_phone ON users (phone);

CREATE TABLE users_role (
                            user_id     UUID        NOT NULL REFERENCES users (id),
                            role_name   VARCHAR(30) NOT NULL REFERENCES roles (name),
                            assigned_by UUID REFERENCES users (id),
                            assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                            reason      VARCHAR(500),
                            PRIMARY KEY (user_id, role_name)
);
CREATE INDEX ix_users_role_role_name ON users_role (role_name);

CREATE TABLE role_audit_log (
                                id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                                user_id      UUID        NOT NULL REFERENCES users (id),
                                role_name    VARCHAR(30) NOT NULL REFERENCES roles (name),
                                action       VARCHAR(10) NOT NULL,
                                performed_by UUID REFERENCES users (id),
                                reason       VARCHAR(500),
                                performed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                                CONSTRAINT ck_role_audit_action CHECK (action IN ('GRANTED', 'REVOKED'))
);
CREATE INDEX ix_role_audit_user_time ON role_audit_log (user_id, performed_at DESC);

CREATE FUNCTION forbid_audit_modification() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_role_audit_append_only
    BEFORE UPDATE OR DELETE ON role_audit_log
    FOR EACH ROW EXECUTE FUNCTION forbid_audit_modification();