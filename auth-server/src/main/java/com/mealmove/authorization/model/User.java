package com.mealmove.authorization.model;

import com.mealmove.authorization.enums.UserStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class  User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, length = 254)
    private String email;

    @Column(nullable = false, unique = true, length = 20)
    private String phone;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "full_name", nullable = false, length = 150)
    private String fullName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 25)
    @Builder.Default
    private UserStatus status = UserStatus.PENDING_VERIFICATION;

    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    @Column(name = "phone_verified_at")
    private Instant phoneVerifiedAt;

    @Column(name = "failed_login_attempts", nullable = false)
    @Builder.Default
    private int failedLoginAttempts = 0;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "suspended_at")
    private Instant suspendedAt;

    @Column(name = "suspension_reason", length = 500)
    private String suspensionReason;

    @OneToMany(mappedBy = "user", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    @Builder.Default
    private Set<UserRole> roles = new HashSet<>();

    @Version
    private Long version;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // ----- roles -----
    public boolean grantRole(Role role, UUID assignedBy, String reason) {
        if (hasRole(role.getName())) {
            return false;
        }
        roles.add(new UserRole(this, role, assignedBy, reason));
        return true;
    }

    public boolean revokeRole(Role role)
    {
        return roles.removeIf(ur -> ur.getRole().getName().equals(role.getName()));
    }

    public boolean hasRole(String roleName) {
        return roles.stream().anyMatch(ur -> ur.getRole().getName().equals(roleName));
    }

    public Set<String> getRoleNames() {
        return roles.stream().map(ur -> ur.getRole().getName()).collect(Collectors.toSet());
    }

    // ----- login protection -----
    public boolean isLocked(Instant now)
    {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    public boolean recordFailedLogin(int maxAttempts, Duration lockDuration, Instant now) {
        failedLoginAttempts++;
        if (failedLoginAttempts >= maxAttempts) {
            lockedUntil = now.plus(lockDuration);
            failedLoginAttempts = 0;
            return true;
        }
        return false;
    }

    public void recordSuccessfulLogin(Instant now) {
        failedLoginAttempts = 0;
        lockedUntil = null;
        lastLoginAt = now;
    }

    // ----- status -----
    public void suspend(String reason, Instant now) {
        status = UserStatus.SUSPENDED;
        suspendedAt = now;
        suspensionReason = reason;
    }

    public void reinstate() {
        status = UserStatus.ACTIVE;
        suspendedAt = null;
        suspensionReason = null;
    }

    public void verifyPhone(Instant now) {
        phoneVerifiedAt = now;
        if (status == UserStatus.PENDING_VERIFICATION) {
            status = UserStatus.ACTIVE;
        }
    }

    public void verifyEmail(Instant now) {
        emailVerifiedAt = now;
    }

    public void setEmail(String email) {
        this.email = email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}
