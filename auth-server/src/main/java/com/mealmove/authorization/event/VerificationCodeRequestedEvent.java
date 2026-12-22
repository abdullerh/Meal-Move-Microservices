// ===== VerificationCodeRequestedEvent.java =====
package com.mealmove.authorization.event;

import com.mealmove.authorization.enums.OtpChannel;

import java.time.Instant;
import java.util.UUID;

/** Asks Communication & Dispatch to deliver a code by SMS or email. */
public record VerificationCodeRequestedEvent(UUID userId, OtpChannel channel, String destination,
                                             String code, Instant expiresAt) {
}