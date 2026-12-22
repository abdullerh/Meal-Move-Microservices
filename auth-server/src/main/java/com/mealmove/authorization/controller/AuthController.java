// ===== AuthController.java =====
package com.mealmove.authorization.controller;

import com.mealmove.authorization.dto.ClientInfo;
import com.mealmove.authorization.dto.request.*;
import com.mealmove.authorization.dto.response.*;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.service.AuthService;
import com.mealmove.authorization.service.OtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final OtpService otpService;

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        return authService.register(request, ClientInfo.from(http));
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return authService.login(request, ClientInfo.from(http));
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest http) {
        return authService.refresh(request.refreshToken(), ClientInfo.from(http));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody LogoutRequest request) {
        authService.logout(request.refreshToken());
    }

    @PostMapping("/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void verify(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody VerifyRequest request) {
        if (jwt == null) {
            throw ApiException.unauthorized("UNAUTHENTICATED", "A valid access token is required");
        }
        otpService.verify(UUID.fromString(jwt.getSubject()), request.channel(), request.code());
    }

    @PostMapping("/verify/resend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resend(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ResendRequest request) {
        otpService.sendCode(UUID.fromString(jwt.getSubject()), request.channel());
    }
}