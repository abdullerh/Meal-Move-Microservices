package com.mealmove.authorization.bootstrap;

import com.mealmove.authorization.enums.AuditAction;
import com.mealmove.authorization.enums.RoleName;
import com.mealmove.authorization.enums.UserStatus;
import com.mealmove.authorization.event.AuthEventPublisher;
import com.mealmove.authorization.event.UserRoleChangedEvent;
import com.mealmove.authorization.model.Role;
import com.mealmove.authorization.model.RoleAuditLog;
import com.mealmove.authorization.model.User;
import com.mealmove.authorization.repository.RoleAuditLogRepository;
import com.mealmove.authorization.repository.RoleRepository;
import com.mealmove.authorization.repository.UserRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the first admin account on startup, from environment variables, if no admin exists yet.
 * This is the ONLY way an admin can be created without already having one - every other route
 * into the system (self-registration, verification approval) can at most grant CUSTOMER, VENDOR
 * or RIDER. Runs on every boot but is a no-op once an admin exists, so it's safe to leave enabled.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Order(1)
public class AdminBootstrapRunner implements ApplicationRunner {

    private final AdminBootstrapProperties props;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final RoleAuditLogRepository roleAuditLogRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthEventPublisher eventPublisher;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!props.enabled()) {
            return;
        }
        if (userRepository.existsUserWithRole(RoleName.ADMIN.name())) {
            return;   // already bootstrapped - nothing to do
        }
        if (isBlank(props.email()) || isBlank(props.password())) {
            log.warn("mealmove.admin-bootstrap.enabled is true but ADMIN_EMAIL / ADMIN_PASSWORD "
                    + "are not set. No admin exists yet. Set both and restart to create one.");
            return;
        }

        Role adminRole = roleRepository.findById(RoleName.ADMIN.name())
                .orElseThrow(() -> new IllegalStateException("ADMIN role missing - check the Flyway seed"));

        // Reuses the account if someone already registered with this email (e.g. the founder
        // signed up normally first); otherwise creates a fresh, pre-activated account.
        User user = userRepository.findByEmail(props.email()).orElseGet(() -> userRepository.save(User.builder()
                .email(props.email())
                .phone(props.phone())
                .passwordHash(passwordEncoder.encode(props.password()))
                .fullName(props.fullName())
                .status(UserStatus.ACTIVE)   // skips OTP verification - this is an operator action, not self-signup
                .build()));

        if (user.grantRole(adminRole, null, "BOOTSTRAP")) {
            roleAuditLogRepository.save(RoleAuditLog.builder()
                    .userId(user.getId())
                    .roleName(adminRole.getName())
                    .action(AuditAction.GRANTED)
                    .reason("BOOTSTRAP")
                    .build());
            // Same outbox hop as every other grant, so notification-service's user_roles
            // table reflects the bootstrap admin without a separate backfill call.
            eventPublisher.publish(new UserRoleChangedEvent(user.getId(), adminRole.getName(),
                    AuditAction.GRANTED, null, "BOOTSTRAP", null, Instant.now()));
        }

        // Email only - never log the password, even though it came from an env var the operator set
        log.warn("Bootstrapped admin account: {}", props.email());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}