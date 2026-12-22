package com.mealmove.authorization.controller;

import com.mealmove.authorization.enums.RoleName;
import com.mealmove.authorization.enums.UserStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import com.mealmove.authorization.service.AdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;


import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Administrative account and role management. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
public class AdminUserController {
    private final AdminService adminService;

    @GetMapping
    public Page<AdminUserResponse> users(@PageableDefault(size = 20) Pageable pageable) {

        return adminService.users(pageable);
    }

    @GetMapping("/{userId}")
    public AdminUserResponse user(@PathVariable UUID userId) {

        return adminService.user(userId);
    }

    @PostMapping("/{userId}/suspend")
    public AdminUserResponse suspend(@AuthenticationPrincipal Jwt jwt,
                                     @PathVariable UUID userId,
                                     @Valid @RequestBody ReasonRequest request) {
        return adminService.suspend(UUID.fromString(jwt.getSubject()), userId, request.reason());
    }

    @PostMapping("/{userId}/reinstate")
    public AdminUserResponse reinstate(@AuthenticationPrincipal Jwt jwt,
                                       @PathVariable UUID userId,
                                       @Valid @RequestBody ReasonRequest request) {
        return adminService.reinstate(UUID.fromString(jwt.getSubject()), userId);
    }

    @PutMapping("/{userId}/roles/{role}")
    public AdminUserResponse grantRole(@AuthenticationPrincipal Jwt jwt,
                                       @PathVariable UUID userId,
                                       @PathVariable RoleName role,
                                       @Valid @RequestBody ReasonRequest request) {
        return adminService.changeRole(UUID.fromString(jwt.getSubject()), userId, role, request.reason(), true);
    }

    @DeleteMapping("/{userId}/roles/{role}")
    public AdminUserResponse revokeRole(@AuthenticationPrincipal Jwt jwt,
                                        @PathVariable UUID userId,
                                        @PathVariable RoleName role,
                                        @Valid @RequestBody ReasonRequest request) {
        return adminService.changeRole(UUID.fromString(jwt.getSubject()), userId, role, request.reason(), false);
    }

    public record ReasonRequest(@NotBlank @Size(max = 500) String reason) {}

    /** Explicit response fields keep password hashes and other internal account data private. */
    public record AdminUserResponse(UUID id, String email, String phone, String fullName,
                                    UserStatus status, Set<RoleName> roles, Instant createdAt) {}
}
