package com.mealmove.authorization.repository;

import com.mealmove.authorization.model.Role;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import java.util.Optional;

public interface RoleRepository extends JpaRepository<Role, String> {
    /** Serialize admin mutations so concurrent requests cannot remove every active admin. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Role r where r.name = 'ADMIN'")
    Optional<Role> lockAdminRole();
}
