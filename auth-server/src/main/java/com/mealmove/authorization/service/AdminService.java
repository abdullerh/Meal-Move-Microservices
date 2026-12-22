package com.mealmove.authorization.service;

import com.mealmove.authorization.controller.AdminUserController.AdminUserResponse;
import com.mealmove.authorization.enums.*;
import com.mealmove.authorization.event.AuthEventPublisher;
import com.mealmove.authorization.event.UserRegisteredEvent;
import com.mealmove.authorization.event.UserRoleChangedEvent;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.*;
import com.mealmove.authorization.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminService {
    private final UserRepository users;
    private final RoleRepository roles;
    private final RoleAuditLogRepository audit;
    private final TokenService tokens;
    private final AuthEventPublisher events;

    public Page<AdminUserResponse> users(Pageable pageable) {
        return users.findAll(pageable).map(AdminService::response);
    }

    public AdminUserResponse user(UUID id) {
        return response(load(id));
    }

    @Transactional
    public AdminUserResponse suspend(UUID actor, UUID id, String reason) {
        authorizeMutation(actor);
        if (actor.equals(id)) {
            throw ApiException.conflict("SELF_SUSPENSION", "You cannot suspend your own account");
        }
        User user = load(id);
        user.suspend(reason, Instant.now());
        tokens.revokeAllForUser(id, RevocationReason.SUSPENDED);
        return response(user);
    }

    @Transactional
    public AdminUserResponse reinstate(UUID actor, UUID id) {
        authorizeMutation(actor);
        User user = load(id);
        if (user.getStatus() == UserStatus.SUSPENDED) {
            user.reinstate();
            // Suspension must not bypass the original phone verification requirement.
            if (user.getPhoneVerifiedAt() == null) user.setStatus(UserStatus.PENDING_VERIFICATION);
        }
        return response(user);
    }

    @Transactional
    public AdminUserResponse changeRole(UUID actor, UUID id, RoleName name, String reason, boolean grant) {
        authorizeMutation(actor);
        if (!grant && name == RoleName.ADMIN && actor.equals(id)) {
            throw ApiException.conflict("SELF_ADMIN_REVOCATION", "You cannot revoke your own ADMIN role");
        }
        User user = load(id);
        Role role = roles.findById(name.name())
                .orElseThrow(() -> ApiException.notFound("ROLE_NOT_FOUND", "Role not found"));
        boolean changed = grant ? user.grantRole(role, actor, reason) : user.revokeRole(role);
        if (changed) {
            AuditAction action = grant ? AuditAction.GRANTED : AuditAction.REVOKED;
            audit.save(RoleAuditLog.builder().userId(id).roleName(name.name()).action(action)
                    .performedBy(actor).reason(reason).build());
            tokens.revokeAllForUser(id, RevocationReason.ROLE_CHANGED);
            events.publish(new UserRoleChangedEvent(id, name.name(), action, actor, reason, null, Instant.now()));
        }
        return response(user);
    }

    /**
     * Republishes {@link UserRegisteredEvent} for one user so notification-service can
     * fill its contact directory. Safe to call repeatedly: the consumer dedupes on the
     * envelope eventId, and the event carries contact fields (not secrets).
     */
    @Transactional
    public void republishRegistered(UUID userId) {
        User user = load(userId);
        events.publish(new UserRegisteredEvent(
                user.getId(), user.getEmail(), user.getPhone(), user.getFullName(), Instant.now()));
    }

    /** Backfill variant: republishes every user. One outbox row per user, one tx. */
    @Transactional
    public int republishAllRegistered() {
        var all = users.findAll();
        for (User u : all) {
            events.publish(new UserRegisteredEvent(
                    u.getId(), u.getEmail(), u.getPhone(), u.getFullName(), Instant.now()));
        }
        return all.size();
    }

    private void authorizeMutation(UUID actor) {
        roles.lockAdminRole().orElseThrow(() -> new IllegalStateException("ADMIN role missing"));
        User admin = load(actor);
        if (admin.getStatus() != UserStatus.ACTIVE || !admin.hasRole(RoleName.ADMIN.name())) {
            throw ApiException.forbidden("ADMIN_ACCESS_REVOKED", "An active administrator account is required");
        }
    }

    private User load(UUID id) {
        return users.findWithRolesById(id)
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
    }

    private static AdminUserResponse response(User user) {
        return new AdminUserResponse(user.getId(), user.getEmail(), user.getPhone(), user.getFullName(),
                user.getStatus(), user.getRoleNames().stream().map(RoleName::valueOf).collect(Collectors.toSet()),
                user.getCreatedAt());
    }
}
