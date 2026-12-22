package com.mealmove.authorization.controller;

import com.mealmove.authorization.enums.AgreementType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import com.mealmove.authorization.service.AdminAgreementService;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/** Administrative access to immutable agreement versions. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/agreements")
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
public class AdminAgreementController {
    private final AdminAgreementService agreementService;

    @GetMapping
    public Page<AgreementResponse> versions(@RequestParam(required = false) AgreementType type,
                                            @PageableDefault(size = 20, sort = "effectiveFrom") Pageable pageable) {
        return agreementService.versions(type, pageable);
    }

    @GetMapping("/{hash}")
    public AgreementResponse version(@PathVariable String hash) {
        return agreementService.version(hash);
    }

    /** Resolve the newest version whose effectiveFrom is at or before the current time. */
    @GetMapping("/current/{type}")
    public AgreementResponse current(@PathVariable AgreementType type) {
        return agreementService.current(type);
    }

    /** A future effectiveFrom schedules the version to become current later. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AgreementResponse publish(@AuthenticationPrincipal Jwt jwt,
                                      @Valid @RequestBody PublishAgreementRequest request) {
        return agreementService.publish(UUID.fromString(jwt.getSubject()), request);
    }

    public record PublishAgreementRequest(@NotNull AgreementType agreementType,
                                          @NotBlank @Size(max = 20) String versionLabel,
                                          @NotBlank String content,
                                          Instant effectiveFrom) {}

    public record AgreementResponse(String hash, AgreementType agreementType, String versionLabel,
                                     String content, Instant effectiveFrom, Instant createdAt) {}
}
