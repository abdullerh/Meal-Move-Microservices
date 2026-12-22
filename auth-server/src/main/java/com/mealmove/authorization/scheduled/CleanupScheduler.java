package com.mealmove.authorization.scheduled;

import com.mealmove.authorization.repository.OtpCodeRepository;
import com.mealmove.authorization.repository.RefreshTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Housekeeping for tables that only ever grow: spent/expired OTP codes and expired refresh
 * tokens. Nothing currently reads a row after it's used or past its expiry, so both are safe to
 * delete outright - this is cleanup, not an audit trail (that's role_audit_log and
 * agreement_acceptances, which are never touched here).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CleanupScheduler {

    private final OtpCodeRepository otpCodeRepository;
    private final RefreshTokenRepository refreshTokenRepository;

    @Scheduled(cron = "0 0 * * * *") // every hour, on the hour
    @Transactional
    public void cleanup() {
        Instant now = Instant.now();
        int otpsDeleted = otpCodeRepository.deleteUsedOrExpired(now);
        int tokensDeleted = refreshTokenRepository.deleteExpiredBefore(now);

        if (otpsDeleted > 0 || tokensDeleted > 0) {
            log.info("Cleanup: removed {} OTP code(s) and {} expired refresh token(s)",
                    otpsDeleted, tokensDeleted);
        }
    }
}