package com.mealmove.authorization.controller;

import com.mealmove.authorization.dto.ClientInfo;
import com.mealmove.authorization.dto.request.SubmitVerificationRequest;
import com.mealmove.authorization.dto.response.VerificationRequestResponse;
import com.mealmove.authorization.service.VerificationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Applicant-facing: apply for VENDOR or RIDER, and check your own applications. */
@RestController
@RequestMapping("/api/v1/verification")
@RequiredArgsConstructor
public class VerificationController {

    private final VerificationService verificationService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    // must have verified their phone/email first - see AccountAccess
    @PreAuthorize("@accountAccess.isActive(authentication)")
    public VerificationRequestResponse apply(@AuthenticationPrincipal Jwt jwt,
                                             @Valid @RequestBody SubmitVerificationRequest request,
                                             HttpServletRequest http) {
        return verificationService.submit(UUID.fromString(jwt.getSubject()), request, ClientInfo.from(http));
    }

    @GetMapping("/mine")
    public List<VerificationRequestResponse> mine(@AuthenticationPrincipal Jwt jwt) {
        return verificationService.myRequests(UUID.fromString(jwt.getSubject()));
    }
}