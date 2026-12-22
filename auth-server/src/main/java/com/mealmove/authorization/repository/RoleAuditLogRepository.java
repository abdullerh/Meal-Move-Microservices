package com.mealmove.authorization.repository;

import com.mealmove.authorization.model.RoleAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RoleAuditLogRepository extends JpaRepository<RoleAuditLog, Long> {

    List<RoleAuditLog> findByUserIdOrderByPerformedAtDesc(UUID userId);
}
