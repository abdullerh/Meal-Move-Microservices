-- FINANCE is a narrow operations role: reads reconciliation reports and receives
-- payment-service's ADMIN_ALERT notifications. Only SUPERADMIN can grant or revoke it
-- (see AdminService.changeRole). A regular ADMIN cannot.
INSERT INTO roles (name) VALUES ('FINANCE');
