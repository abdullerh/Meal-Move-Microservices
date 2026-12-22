package com.mealmove.notification.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Mirror of auth-server's VerificationCodeRequestedEvent. Channel values match
 * auth-server's OtpChannel enum: EMAIL, PHONE. Destination is already resolved
 * on the producer side so we don't touch the directory for OTPs.
 */
public record VerificationCodeRequestedEvent(UUID userId, String channel, String destination,
                                             String code, Instant expiresAt) {}
