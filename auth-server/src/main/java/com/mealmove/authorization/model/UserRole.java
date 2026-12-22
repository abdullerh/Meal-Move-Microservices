package com.mealmove.authorization.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Current role assignment, with who granted it and why. History lives in role_audit_log. */
@Entity
@Table(name = "users_role")
@Getter
@NoArgsConstructor
public class UserRole {

    @EmbeddedId
    private UserRoleId id = new UserRoleId();

    @ManyToOne(fetch = FetchType.LAZY)
    @MapsId("userId")
    @JoinColumn(name = "user_id")
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @MapsId("roleName")
    @JoinColumn(name = "role_name")
    private Role role;

    /** NULL = granted by the system (e.g. the default CUSTOMER role at registration). */
    @Column(name = "assigned_by", updatable = false)
    private UUID assignedBy;

    @CreationTimestamp
    @Column(name = "assigned_at", nullable = false, updatable = false)
    private Instant assignedAt;

    @Column(length = 500, updatable = false)
    private String reason;

    UserRole(User user, Role role, UUID assignedBy, String reason) {
        this.user = user;
        this.role = role;
        this.assignedBy = assignedBy;
        this.reason = reason;
    }

    // Equality by role only: instances live in one user's collection, and the user's id may not
    // exist yet when the object is first added to the set.
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof UserRole other)) return false;
        return Objects.equals(role.getName(), other.role.getName());
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(role.getName());
    }
}
