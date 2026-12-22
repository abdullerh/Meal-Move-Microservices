package com.mealmove.notification.inbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface UserRoleRepository extends JpaRepository<UserRole, UserRole.Id> {

    /** Distinct userIds for an audience lookup. Used by the fan-out path. */
    @Query("SELECT DISTINCT r.userId FROM UserRole r WHERE r.roleName IN :roles")
    List<UUID> findDistinctUserIdsByRoleNameIn(@Param("roles") Set<String> roles);

    @Modifying
    @Query("DELETE FROM UserRole r WHERE r.userId = :userId AND r.roleName = :roleName")
    int deleteByUserIdAndRoleName(@Param("userId") UUID userId, @Param("roleName") String roleName);
}
