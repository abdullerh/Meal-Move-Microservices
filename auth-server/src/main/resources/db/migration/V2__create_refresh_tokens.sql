-- V2__create_refresh_tokens.sql
CREATE TABLE refresh_tokens (
                                id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                                user_id        UUID        NOT NULL REFERENCES users (id),
                                family_id      UUID        NOT NULL,
                                token_hash     VARCHAR(64) NOT NULL UNIQUE,
                                expires_at     TIMESTAMPTZ NOT NULL,
                                created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
                                used_at        TIMESTAMPTZ,
                                revoked_at     TIMESTAMPTZ,
                                revoked_reason VARCHAR(30),
                                replaced_by    UUID REFERENCES refresh_tokens (id),
                                user_agent     VARCHAR(300),
                                ip_address     VARCHAR(45)
);
CREATE INDEX ix_refresh_tokens_user ON refresh_tokens (user_id);
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);
CREATE INDEX ix_refresh_tokens_expiry ON refresh_tokens (expires_at);