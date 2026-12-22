package com.mealmove.authorization.repository;

import com.mealmove.authorization.model.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    // lower() on both sides so the lower(email) unique index is used
    @Query("select u from User u where lower(u.email) = lower(:email)")
    Optional<User> findByEmail(@Param("email") String email);

    /** Loads roles in the same query - use when building a token or checking permissions. */
    @EntityGraph(attributePaths = {"roles", "roles.role"})
    @Query("select u from User u where lower(u.email) = lower(:email)")
    Optional<User> findWithRolesByEmail(@Param("email") String email);

    @EntityGraph(attributePaths = {"roles", "roles.role"})
    Optional<User> findWithRolesById(UUID id);

    Optional<User> findByPhone(String phone);

    @Query("select count(u) > 0 from User u where lower(u.email) = lower(:email)")
    boolean existsByEmail(@Param("email") String email);

    boolean existsByPhone(String phone);

    /** Checks current role assignments, regardless of account status (e.g. for admin bootstrap). */
    @Query("select count(u) > 0 from User u join u.roles ur where ur.role.name = :roleName")
    boolean existsUserWithRole(@Param("roleName") String roleName);
}
