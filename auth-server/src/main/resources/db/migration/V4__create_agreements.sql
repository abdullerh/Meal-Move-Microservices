-- V4__create_agreements.sql
CREATE TABLE agreement_versions (
                                    hash           VARCHAR(64) PRIMARY KEY,
                                    agreement_type VARCHAR(30) NOT NULL,
                                    version_label  VARCHAR(20) NOT NULL,
                                    content        TEXT        NOT NULL,
                                    effective_from TIMESTAMPTZ NOT NULL,
                                    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
                                    CONSTRAINT ck_agreement_type CHECK (agreement_type IN
                                                                        ('CUSTOMER_TERMS', 'VENDOR_TERMS', 'RIDER_TERMS', 'PRIVACY_POLICY')),
                                    CONSTRAINT ux_agreement_type_label UNIQUE (agreement_type, version_label)
);

CREATE TABLE agreement_acceptances (
                                       id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                                       user_id      UUID         NOT NULL REFERENCES users (id),
                                       version_hash VARCHAR(64)  NOT NULL REFERENCES agreement_versions (hash),
                                       ip_address   VARCHAR(45)  NOT NULL,
                                       device_info  VARCHAR(300) NOT NULL,
                                       accepted_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                       CONSTRAINT ux_acceptance_user_version UNIQUE (user_id, version_hash)
);
CREATE INDEX ix_acceptance_user ON agreement_acceptances (user_id);

CREATE TRIGGER trg_agreement_versions_immutable
    BEFORE UPDATE OR DELETE ON agreement_versions
    FOR EACH ROW EXECUTE FUNCTION forbid_audit_modification();

CREATE TRIGGER trg_acceptances_append_only
    BEFORE UPDATE OR DELETE ON agreement_acceptances
    FOR EACH ROW EXECUTE FUNCTION forbid_audit_modification();