-- V3__create_verification.sql
CREATE TABLE otp_codes (
                           id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                           user_id     UUID        NOT NULL REFERENCES users (id),
                           channel     VARCHAR(10) NOT NULL,
                           code_hash   VARCHAR(64) NOT NULL,
                           attempts    INT         NOT NULL DEFAULT 0,
                           expires_at  TIMESTAMPTZ NOT NULL,
                           consumed_at TIMESTAMPTZ,
                           created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
                           CONSTRAINT ck_otp_channel CHECK (channel IN ('EMAIL', 'PHONE')),
                           CONSTRAINT ck_otp_attempts CHECK (attempts >= 0)
);
CREATE INDEX ix_otp_user_channel ON otp_codes (user_id, channel, created_at DESC);

CREATE TABLE verification_requests (
                                       id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                                       user_id          UUID        NOT NULL REFERENCES users (id),
                                       role_name        VARCHAR(30) NOT NULL REFERENCES roles (name),
                                       level            VARCHAR(10) NOT NULL DEFAULT 'BASIC',
                                       status           VARCHAR(10) NOT NULL DEFAULT 'PENDING',
                                       reviewed_by      UUID REFERENCES users (id),
                                       reviewed_at      TIMESTAMPTZ,
                                       rejection_reason VARCHAR(500),
                                       reviewer_notes   VARCHAR(1000),
                                       created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
                                       version          BIGINT      NOT NULL DEFAULT 0,
                                       CONSTRAINT ck_vr_role CHECK (role_name IN ('VENDOR', 'RIDER')),
                                       CONSTRAINT ck_vr_level CHECK (level IN ('BASIC', 'STANDARD')),
                                       CONSTRAINT ck_vr_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED'))
);
CREATE UNIQUE INDEX ux_vr_one_pending ON verification_requests (user_id, role_name) WHERE status = 'PENDING';
CREATE INDEX ix_vr_status_created ON verification_requests (status, created_at);

CREATE TABLE verification_documents (
                                        id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                                        request_id   UUID         NOT NULL REFERENCES verification_requests (id),
                                        doc_type     VARCHAR(40)  NOT NULL,
                                        storage_key  VARCHAR(300) NOT NULL,
                                        content_type VARCHAR(100) NOT NULL,
                                        size_bytes   BIGINT       NOT NULL,
                                        sha256       VARCHAR(64)  NOT NULL,
                                        created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                        CONSTRAINT ck_vd_size CHECK (size_bytes > 0)
);
CREATE INDEX ix_vd_request ON verification_documents (request_id);