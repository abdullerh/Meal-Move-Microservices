// ===== service/impl/AuthServiceImpl.java =====
package com.mealmove.authorization.service.impl;

import com.mealmove.authorization.config.LockoutProperties;
import com.mealmove.authorization.dto.response.AuthResponse;
import com.mealmove.authorization.dto.ClientInfo;
import com.mealmove.authorization.dto.request.LoginRequest;
import com.mealmove.authorization.dto.request.RegisterRequest;
import com.mealmove.authorization.enums.AuditAction;
import com.mealmove.authorization.enums.OtpChannel;
import com.mealmove.authorization.enums.RoleName;
import com.mealmove.authorization.enums.UserStatus;
import com.mealmove.authorization.event.AuthEventPublisher;
import com.mealmove.authorization.event.UserRegisteredEvent;
import com.mealmove.authorization.event.UserRoleChangedEvent;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.Role;
import com.mealmove.authorization.model.RoleAuditLog;
import com.mealmove.authorization.model.User;
import com.mealmove.authorization.repository.RoleAuditLogRepository;
import com.mealmove.authorization.repository.RoleRepository;
import com.mealmove.authorization.repository.UserRepository;
import com.mealmove.authorization.service.AuthService;
import com.mealmove.authorization.service.OtpService;
import com.mealmove.authorization.service.TokenService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final RoleAuditLogRepository roleAuditLogRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final OtpService otpService;
    private final AuthEventPublisher eventPublisher;
    private final LockoutProperties lockout;

    private String dummyHash;

    @PostConstruct
    void init() {
        dummyHash = passwordEncoder.encode("not-a-real-password");
    }

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request, ClientInfo client) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        String phone = request.phone().trim();

        if (userRepository.existsByEmail(email)) {
            throw ApiException.conflict("EMAIL_TAKEN", "An account with this email already exists");
        }
        if (userRepository.existsByPhone(phone)) {
            throw ApiException.conflict("PHONE_TAKEN", "An account with this phone number already exists");
        }

        User user = userRepository.save(User.builder()
                .email(email)
                .phone(phone)
                .passwordHash(passwordEncoder.encode(request.password()))
                .fullName(request.fullName().trim())
                .build());

        Role customer = roleRepository.findById(RoleName.CUSTOMER.name())
                .orElseThrow(() -> new IllegalStateException("CUSTOMER role missing - check the Flyway seed"));
        user.grantRole(customer, null, "SELF_REGISTRATION");
        roleAuditLogRepository.save(RoleAuditLog.builder()
                .userId(user.getId())
                .roleName(customer.getName())
                .action(AuditAction.GRANTED)
                .reason("SELF_REGISTRATION")
                .build());

        otpService.sendCode(user.getId(), OtpChannel.PHONE);
        eventPublisher.publish(new UserRegisteredEvent(
                user.getId(), user.getEmail(), user.getPhone(), user.getFullName(), Instant.now()));
        // The CUSTOMER role was granted inside this tx; publish the matching role-changed
        // event so notification-service's user_roles table reflects every self-registration
        // without needing the admin backfill endpoint to run first.
        eventPublisher.publish(new UserRoleChangedEvent(user.getId(), customer.getName(),
                AuditAction.GRANTED, null, "SELF_REGISTRATION", null, Instant.now()));

        return tokenService.issueSession(user, client);
    }

    // noRollbackFor: the failed-attempt counter must be saved even though we throw
    @Override
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponse login(LoginRequest request, ClientInfo client) {
        Instant now = Instant.now();
        String email = request.email().trim().toLowerCase(Locale.ROOT);

        User user = userRepository.findWithRolesByEmail(email).orElse(null);
        if (user == null) {
            passwordEncoder.matches(request.password(), dummyHash);
            throw invalidCredentials();
        }

        if (user.isLocked(now)) {
            throw invalidCredentials();
        }

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            boolean nowLocked = user.recordFailedLogin(lockout.maxFailedAttempts(), lockout.duration(), now);
            if (nowLocked) {
                log.warn("Account {} locked after repeated failed logins", user.getId());
            }
            throw invalidCredentials();
        }

        if (user.getStatus() == UserStatus.SUSPENDED) {
            throw ApiException.forbidden("ACCOUNT_SUSPENDED", "This account has been suspended. Contact support.");
        }

        user.recordSuccessfulLogin(now);
        return tokenService.issueSession(user, client);
    }

    @Override
    public AuthResponse refresh(String refreshToken, ClientInfo client) {
        return tokenService.rotate(refreshToken, client);
    }

    @Override
    public void logout(String refreshToken) {
        tokenService.revokeSession(refreshToken);
    }

    private static ApiException invalidCredentials() {
        return ApiException.unauthorized("INVALID_CREDENTIALS",
                "Invalid credentials, or the account is temporarily locked");
    }
}