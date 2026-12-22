package com.mealmove.authorization.service;

import com.mealmove.authorization.controller.AdminAgreementController.PublishAgreementRequest;
import com.mealmove.authorization.enums.AgreementType;
import com.mealmove.authorization.enums.UserStatus;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.AgreementVersion;
import com.mealmove.authorization.model.Role;
import com.mealmove.authorization.model.User;
import com.mealmove.authorization.repository.*;
import com.mealmove.authorization.util.HashUtils;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminAgreementServiceTest {
    private final AgreementVersionRepository versions = mock(AgreementVersionRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final AdminAgreementService service = new AdminAgreementService(versions, roles, users, entityManager);
    private final UUID actor = UUID.randomUUID();
    private final PublishAgreementRequest request = new PublishAgreementRequest(
            AgreementType.CUSTOMER_TERMS, "v1", "Terms text", Instant.parse("2027-01-01T00:00:00Z"));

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
    void publishingInsertsContentHashWithoutMergingExistingVersions() {
        var result = service.publish(actor, request);
        assertEquals(HashUtils.sha256Hex(request.content()), result.hash());
        ArgumentCaptor<AgreementVersion> saved = ArgumentCaptor.forClass(AgreementVersion.class);
        verify(entityManager).persist(saved.capture());
        assertEquals(request.effectiveFrom(), saved.getValue().getEffectiveFrom());
        verify(entityManager).flush();
        verify(entityManager, never()).merge(any());
    }

    @Test
    void duplicateContentIsRejectedWithoutWriting() {
        when(versions.existsById(HashUtils.sha256Hex(request.content()))).thenReturn(true);
        assertThrows(ApiException.class, () -> service.publish(actor, request));
        verifyNoInteractions(entityManager);
    }

    @Test
    void duplicateLabelIsRejectedWithoutWriting() {
        when(versions.existsByAgreementTypeAndVersionLabel(request.agreementType(), request.versionLabel()))
                .thenReturn(true);
        assertThrows(ApiException.class, () -> service.publish(actor, request));
        verifyNoInteractions(entityManager);
    }

    @Test
    void ambiguousEffectiveTimeIsRejectedWithoutWriting() {
        when(versions.existsByAgreementTypeAndEffectiveFrom(request.agreementType(), request.effectiveFrom()))
                .thenReturn(true);
        assertThrows(ApiException.class, () -> service.publish(actor, request));
        verifyNoInteractions(entityManager);
    }
}
