-- Role membership mirror synced from auth-server's user-role-changed events. Used to fan
-- out notification-requested events to everyone holding one of the listed audience roles
-- (e.g. ADMIN_ALERT -> all SUPERADMINs and FINANCE holders).
CREATE TABLE user_roles (
    user_id    UUID        NOT NULL,
    role_name  VARCHAR(32) NOT NULL,
    granted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, role_name)
);
CREATE INDEX ix_user_roles_role ON user_roles (role_name);
