package com.mealmove.notification.inbox;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row per (user, role) currently granted. Synced from user-role-changed events:
 * GRANTED upserts, REVOKED removes. Keeps notification-service's audience queries
 * off of auth-server at request time.
 */
@Entity
@Table(name = "user_roles")
@IdClass(UserRole.Id.class)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class UserRole {
    @jakarta.persistence.Id @Column(name = "user_id", nullable = false, updatable = false) private UUID userId;
    @jakarta.persistence.Id @Column(name = "role_name", nullable = false, updatable = false, length = 32) private String roleName;
    @CreationTimestamp @Column(name = "granted_at", nullable = false, updatable = false) private Instant grantedAt;

    @NoArgsConstructor @AllArgsConstructor
    public static class Id implements Serializable {
        private UUID userId;
        private String roleName;

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Id other)) return false;
            return Objects.equals(userId, other.userId) && Objects.equals(roleName, other.roleName);
        }
        @Override public int hashCode() { return Objects.hash(userId, roleName); }
    }
}
