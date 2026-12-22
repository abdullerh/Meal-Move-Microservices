// ===== service/impl/OtpServiceImpl.java =====
package com.mealmove.authorization.service.impl;

import com.mealmove.authorization.config.OtpProperties;
import com.mealmove.authorization.enums.OtpChannel;
import com.mealmove.authorization.event.AuthEventPublisher;
import com.mealmove.authorization.event.VerificationCodeRequestedEvent;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.OtpCode;
import com.mealmove.authorization.model.User;
import com.mealmove.authorization.repository.OtpCodeRepository;
import com.mealmove.authorization.repository.UserRepository;
import com.mealmove.authorization.service.OtpService;
import com.mealmove.authorization.util.HashUtils;
import com.mealmove.authorization.util.TokenUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OtpServiceImpl implements OtpService {

    private final OtpCodeRepository otpCodeRepository;
    private final UserRepository userRepository;
    private final OtpProperties props;
    private final AuthEventPublisher eventPublisher;

    @Override
    @Transactional
    public void sendCode(UUID userId, OtpChannel channel) {
        User user = loadUser(userId);

        if (isVerified(user, channel)) {
            throw ApiException.conflict("ALREADY_VERIFIED", "This " + label(channel) + " is already verified");
        }

        Instant now = Instant.now();
        long sentLastHour = otpCodeRepository.countByUserIdAndChannelAndCreatedAtAfter(
                userId, channel, now.minus(1, ChronoUnit.HOURS));
        if (sentLastHour >= props.maxSendsPerHour()) {
            throw ApiException.tooManyRequests("OTP_RATE_LIMITED", "Too many codes requested. Try again later.");
        }

        String code = TokenUtils.newOtp();
        Instant expiresAt = now.plus(props.ttl());

        otpCodeRepository.save(OtpCode.builder()
                .userId(userId)
                .channel(channel)
                .codeHash(hash(userId, channel, code))
                .expiresAt(expiresAt)
                .build());

        String destination = channel == OtpChannel.PHONE ? user.getPhone() : user.getEmail();
        eventPublisher.publish(new VerificationCodeRequestedEvent(userId, channel, destination, code, expiresAt));
    }

    // noRollbackFor: a wrong guess must still be COUNTED, or the attempt limit would never trigger
    @Override
    @Transactional(noRollbackFor = ApiException.class)
    public void verify(UUID userId, OtpChannel channel, String code) {
        User user = loadUser(userId);

        if (isVerified(user, channel)) {
            return;
        }

        OtpCode otp = otpCodeRepository
                .findFirstByUserIdAndChannelAndConsumedAtIsNullOrderByCreatedAtDesc(userId, channel)
                .orElseThrow(() -> ApiException.badRequest("INVALID_CODE", "No active code. Request a new one."));

        Instant now = Instant.now();
        if (!otp.isUsable(now, props.maxAttempts())) {
            throw ApiException.badRequest("CODE_EXPIRED",
                    "This code has expired or had too many attempts. Request a new one.");
        }

        otp.registerAttempt();

        boolean matches = MessageDigest.isEqual(
                otp.getCodeHash().getBytes(StandardCharsets.UTF_8),
                hash(userId, channel, code).getBytes(StandardCharsets.UTF_8));
        if (!matches) {
            throw ApiException.badRequest("INVALID_CODE", "Incorrect code");
        }

        otp.consume(now);
        if (channel == OtpChannel.PHONE) {
            user.verifyPhone(now);
        } else {
            user.verifyEmail(now);
        }
    }

    private User loadUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("UNKNOWN_USER", "Account not found"));
    }

    private static boolean isVerified(User user, OtpChannel channel) {
        return channel == OtpChannel.PHONE
                ? user.getPhoneVerifiedAt() != null
                : user.getEmailVerifiedAt() != null;
    }

    private static String label(OtpChannel channel) {
        return channel == OtpChannel.PHONE ? "phone number" : "email address";
    }

    private String hash(UUID userId, OtpChannel channel, String code) {
        return HashUtils.hmacSha256Hex(props.secret(), userId + ":" + channel + ":" + code);
    }
}