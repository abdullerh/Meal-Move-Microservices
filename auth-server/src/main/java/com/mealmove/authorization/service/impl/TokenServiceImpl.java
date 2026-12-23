// ===== service/impl/TokenServiceImpl.java =====
package com.mealmove.authorization.service.impl;

import com.mealmove.authorization.config.JwtProperties;
import com.mealmove.authorization.dto.response.AuthResponse;
import com.mealmove.authorization.dto.ClientInfo;
import com.mealmove.authorization.enums.RevocationReason;
import com.mealmove.authorization.enums.UserStatus;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.RefreshToken;
import com.mealmove.authorization.model.User;
import com.mealmove.authorization.repository.RefreshTokenRepository;
import com.mealmove.authorization.repository.UserRepository;
import com.mealmove.authorization.service.TokenService;
import com.mealmove.authorization.util.HashUtils;
import com.mealmove.authorization.util.TokenUtils;
import com.nimbusds.jose.jwk.RSAKey;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TokenServiceImpl implements TokenService {

    private final JwtEncoder jwtEncoder;
    private final RSAKey rsaKey;
    private final JwtProperties jwtProperties;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;

    @Override
    @Transactional
    public AuthResponse issueSession(User user, ClientInfo client) {
        return createTokens(user, UUID.randomUUID(), client, null);
    }

    // noRollbackFor: when we reject a replayed token we must still COMMIT the revocation
    @Override
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponse rotate(String rawRefreshToken, ClientInfo client) {
        Instant now = Instant.now();

        RefreshToken token = refreshTokenRepository.findByTokenHash(HashUtils.sha256Hex(rawRefreshToken))
                .orElseThrow(TokenServiceImpl::invalidRefreshToken);

        if (token.isUsed()) {
            refreshTokenRepository.revokeFamily(token.getFamilyId(), RevocationReason.REUSE_DETECTED, now);
            throw invalidRefreshToken();
        }
        if (!token.isUsable(now)) {
            throw invalidRefreshToken();
        }

        User user = userRepository.findWithRolesById(token.getUserId())
                .orElseThrow(TokenServiceImpl::invalidRefreshToken);

        if (user.getStatus() == UserStatus.SUSPENDED) {
            refreshTokenRepository.revokeAllForUser(user.getId(), RevocationReason.SUSPENDED, now);
            throw ApiException.forbidden("ACCOUNT_SUSPENDED", "This account has been suspended. Contact support.");
        }

        return createTokens(user, token.getFamilyId(), client, token);
    }

    @Override
    @Transactional
    public void revokeSession(String rawRefreshToken) {
        refreshTokenRepository.findByTokenHash(HashUtils.sha256Hex(rawRefreshToken))
                .ifPresent(token -> refreshTokenRepository.revokeFamily(
                        token.getFamilyId(), RevocationReason.LOGOUT, Instant.now()));
    }

    @Override
    @Transactional
    public void revokeAllForUser(UUID userId, RevocationReason reason) {
        refreshTokenRepository.revokeAllForUser(userId, reason, Instant.now());
    }

    private AuthResponse createTokens(User user, UUID familyId, ClientInfo client, RefreshToken previous) {
        Instant now = Instant.now();
        Set<String> roles = user.getRoleNames();

        String rawRefresh = TokenUtils.newRefreshToken();
        RefreshToken next = refreshTokenRepository.save(RefreshToken.builder()
                .userId(user.getId())
                .familyId(familyId)
                .tokenHash(HashUtils.sha256Hex(rawRefresh))
                .expiresAt(now.plus(jwtProperties.refreshTtlFor(roles)))
                .userAgent(client.userAgent())
                .ipAddress(client.ipAddress())
                .build());

        if (previous != null) {
            previous.markRotated(next.getId(), now);
        }

        return new AuthResponse(
                signAccessToken(user, roles, now),
                rawRefresh,
                "Bearer",
                jwtProperties.accessTokenTtl().toSeconds(),
                AuthResponse.UserSummary.from(user));
    }

    private String signAccessToken(User user, Set<String> roles, Instant now) {
        List<String> sortedRoles = roles.stream().sorted().toList();

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(user.getId().toString())
                .issuedAt(now)
                .expiresAt(now.plus(jwtProperties.accessTokenTtl()))
                .id(UUID.randomUUID().toString())
                .claim("roles", sortedRoles)
                .claim("status", user.getStatus().name())
                // Payment-service needs the customer's email to initialise a Paystack transaction;
                // claims-in-token saves a per-request lookup back to auth-server for every payment.
                .claim("email", user.getEmail())
                // Payment-service's payout-account submission matches the account name Paystack
                // returns against the owner's name from a trusted source. Taking it from the
                // token means no hop back to auth-server and no way for a client to supply it.
                .claim("full_name", user.getFullName())
                .build();

        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(rsaKey.getKeyID()).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static ApiException invalidRefreshToken() {
        return ApiException.unauthorized("INVALID_REFRESH_TOKEN", "Invalid or expired refresh token");
    }
}