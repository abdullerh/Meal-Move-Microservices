package com.mealmove.authorization.service;

import com.mealmove.authorization.enums.*;
import com.mealmove.authorization.event.AuthEventPublisher;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.Role;
import com.mealmove.authorization.model.User;
import com.mealmove.authorization.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final RoleAuditLogRepository audit = mock(RoleAuditLogRepository.class);
    private final TokenService tokens = mock(TokenService.class);
    private final AuthEventPublisher events = mock(AuthEventPublisher.class);
    private final AdminService service = new AdminService(users, roles, audit, tokens, events);
    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @BeforeEach
    void admin() {
        Role role = mock(Role.class);
        when(role.getName()).thenReturn("ADMIN");
        when(roles.lockAdminRole()).thenReturn(Optional.of(role));
        User admin = User.builder().id(actor).status(UserStatus.ACTIVE).build();
        admin.grantRole(role, actor, "bootstrap");
        when(users.findWithRolesById(actor)).thenReturn(Optional.of(admin));
    }

    @Test
    void cannotSuspendSelfOrRevokeOwnAdminRole() {
        assertThrows(ApiException.class, () -> service.suspend(actor, actor, "test"));
        assertThrows(ApiException.class, () -> service.changeRole(actor, actor, RoleName.ADMIN, "test", false));
        verifyNoInteractions(tokens, audit, events);
    }

    @Test
    void suspensionRevokesSessions() {
        User user = User.builder().id(target).status(UserStatus.ACTIVE).build();
        when(users.findWithRolesById(target)).thenReturn(Optional.of(user));
        assertEquals(UserStatus.SUSPENDED, service.suspend(actor, target, "abuse").status());
        assertEquals("abuse", user.getSuspensionReason());
        verify(tokens).revokeAllForUser(target, RevocationReason.SUSPENDED);
    }

    @Test
    void reinstatementDoesNotBypassPhoneVerification() {
        User user = User.builder().id(target).status(UserStatus.SUSPENDED).build();
        when(users.findWithRolesById(target)).thenReturn(Optional.of(user));
        assertEquals(UserStatus.PENDING_VERIFICATION, service.reinstate(actor, target).status());
    }

    @Test
    void revokedAdminTokenCannotMutateAccounts() {
        when(users.findWithRolesById(actor)).thenReturn(Optional.of(User.builder().id(actor)
                .status(UserStatus.ACTIVE).build()));
        assertThrows(ApiException.class, () -> service.suspend(actor, target, "test"));
        verify(users, never()).findWithRolesById(target);
        verifyNoInteractions(tokens);
    }

    @Test
    void roleGrantRecordsActorAndRevokesSessions() {
        Role role = mock(Role.class);
        when(role.getName()).thenReturn("CUSTOMER");
        when(roles.findById("CUSTOMER")).thenReturn(Optional.of(role));
        when(users.findWithRolesById(target)).thenReturn(Optional.of(User.builder().id(target).build()));
        assertTrue(service.changeRole(actor, target, RoleName.CUSTOMER, "support", true)
                .roles().contains(RoleName.CUSTOMER));
        verify(audit).save(argThat(log -> log.getPerformedBy().equals(actor)
                && log.getAction() == AuditAction.GRANTED && log.getReason().equals("support")));
        verify(tokens).revokeAllForUser(target, RevocationReason.ROLE_CHANGED);
        verify(events).publish(any(com.mealmove.authorization.event.UserRoleChangedEvent.class));
    }

    @Test
    void repeatedRoleGrantDoesNotDuplicateAuditOrRevokeSessions() {
        Role role = mock(Role.class);
        when(role.getName()).thenReturn("CUSTOMER");
        when(roles.findById("CUSTOMER")).thenReturn(Optional.of(role));
        User user = User.builder().id(target).build();
        user.grantRole(role, actor, "existing");
        when(users.findWithRolesById(target)).thenReturn(Optional.of(user));
        service.changeRole(actor, target, RoleName.CUSTOMER, "again", true);
        verifyNoInteractions(audit, tokens, events);
    }

    // --- FINANCE / SUPERADMIN privilege guard ---
    // An ADMIN who does NOT also hold SUPERADMIN can't touch these two roles. The regression
    // check below proves VENDOR is still free to grant.

    @Test
    void adminCannotGrantFinance() {
        ApiException ex = assertThrows(ApiException.class,
                () -> service.changeRole(actor, target, RoleName.FINANCE, "ops hire", true));
        assertEquals("SUPERADMIN_PRIVILEGE_REQUIRED", ex.getCode());
        verify(users, never()).findWithRolesById(target);
        verifyNoInteractions(audit, tokens, events);
    }

    @Test
    void adminCannotRevokeFinance() {
        ApiException ex = assertThrows(ApiException.class,
                () -> service.changeRole(actor, target, RoleName.FINANCE, "ops off-boarding", false));
        assertEquals("SUPERADMIN_PRIVILEGE_REQUIRED", ex.getCode());
        verify(users, never()).findWithRolesById(target);
        verifyNoInteractions(audit, tokens, events);
    }

    @Test
    void adminCannotGrantSuperadmin() {
        ApiException ex = assertThrows(ApiException.class,
                () -> service.changeRole(actor, target, RoleName.SUPERADMIN, "escalate", true));
        assertEquals("SUPERADMIN_PRIVILEGE_REQUIRED", ex.getCode());
        verify(users, never()).findWithRolesById(target);
        verifyNoInteractions(audit, tokens, events);
    }

    @Test
    void adminCannotRevokeSuperadmin() {
        ApiException ex = assertThrows(ApiException.class,
                () -> service.changeRole(actor, target, RoleName.SUPERADMIN, "demote", false));
        assertEquals("SUPERADMIN_PRIVILEGE_REQUIRED", ex.getCode());
        verify(users, never()).findWithRolesById(target);
        verifyNoInteractions(audit, tokens, events);
    }

    @Test
    void adminCanStillGrantVendor() {
        Role vendor = mock(Role.class);
        when(vendor.getName()).thenReturn("VENDOR");
        when(roles.findById("VENDOR")).thenReturn(Optional.of(vendor));
        when(users.findWithRolesById(target)).thenReturn(Optional.of(User.builder().id(target).build()));
        assertTrue(service.changeRole(actor, target, RoleName.VENDOR, "approved", true)
                .roles().contains(RoleName.VENDOR));
        verify(audit).save(any());
        verify(tokens).revokeAllForUser(target, RevocationReason.ROLE_CHANGED);
        verify(events).publish(any(com.mealmove.authorization.event.UserRoleChangedEvent.class));
    }

    @Test
    void superadminMayGrantFinance() {
        // Actor holds both ADMIN (to satisfy authorizeMutation) and SUPERADMIN (to clear
        // the new high-privilege guard). This is the SUPERADMIN operational pattern.
        Role adminRole = mock(Role.class);
        when(adminRole.getName()).thenReturn("ADMIN");
        Role superadminRole = mock(Role.class);
        when(superadminRole.getName()).thenReturn("SUPERADMIN");
        User superadmin = User.builder().id(actor).status(UserStatus.ACTIVE).build();
        superadmin.grantRole(adminRole, actor, "bootstrap");
        superadmin.grantRole(superadminRole, actor, "escalate");
        when(users.findWithRolesById(actor)).thenReturn(Optional.of(superadmin));

        Role financeRole = mock(Role.class);
        when(financeRole.getName()).thenReturn("FINANCE");
        when(roles.findById("FINANCE")).thenReturn(Optional.of(financeRole));
        when(users.findWithRolesById(target)).thenReturn(Optional.of(User.builder().id(target).build()));

        assertTrue(service.changeRole(actor, target, RoleName.FINANCE, "controller hire", true)
                .roles().contains(RoleName.FINANCE));
        verify(events).publish(any(com.mealmove.authorization.event.UserRoleChangedEvent.class));
    }
}
