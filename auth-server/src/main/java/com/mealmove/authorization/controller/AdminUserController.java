package com.mealmove.authorization.controller;

import com.mealmove.authorization.enums.RoleName;
import com.mealmove.authorization.enums.UserStatus;
import com.mealmove.authorization.exception.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import com.mealmove.authorization.service.AdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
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

    /**
     * Backfill helper for notification-service's directory tables. Either {@code userId}
     * or {@code all=true} is required. Republishes the user-registered event AND one
     * user-role-changed(GRANTED, reason="BACKFILL") event per role the user holds.
     * The consumer dedupes on envelope eventId so running this repeatedly is safe, and
     * vendor-service ignores BACKFILL events so no vendor_profiles rows are rewritten.
     */
    @PostMapping("/republish-registered")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RepublishResponse republishRegistered(@RequestParam(required = false) UUID userId,
                                                 @RequestParam(required = false, defaultValue = "false") boolean all) {
        if (userId == null && !all) {
            throw ApiException.badRequest("USERID_OR_ALL_REQUIRED",
                    "Provide userId or all=true");
        }
        if (userId != null) {
            int roles = adminService.republishRegistered(userId);
            return new RepublishResponse(1, roles);
        }
        AdminService.BackfillCounts counts = adminService.republishAllRegistered();
        return new RepublishResponse(counts.usersRepublished(), counts.rolesRepublished());
    }

    public record ReasonRequest(@NotBlank @Size(max = 500) String reason) {}

    public record RepublishResponse(int usersRepublished, int rolesRepublished) {}

    /** Explicit response fields keep password hashes and other internal account data private. */
    public record AdminUserResponse(UUID id, String email, String phone, String fullName,
                                    UserStatus status, Set<RoleName> roles, Instant createdAt) {}
}
