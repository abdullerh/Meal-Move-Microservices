package com.mealmove.authorization.model;

import com.mealmove.authorization.enums.AuditAction;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

/** Append-only history of role grants/revokes (the database rejects UPDATE and DELETE). */
@Entity
@Table(name = "role_audit_log")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RoleAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "role_name", nullable = false, updatable = false, length = 30)
    private String roleName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 10)
    private AuditAction action;

    /** NULL = performed by the system. */
    @Column(name = "performed_by", updatable = false)
    private UUID performedBy;

    @Column(length = 500, updatable = false)
    private String reason;

    @CreationTimestamp
    @Column(name = "performed_at", nullable = false, updatable = false)
    private Instant performedAt;
}
