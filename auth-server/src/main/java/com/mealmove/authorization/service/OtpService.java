// ===== service/OtpService.java =====
package com.mealmove.authorization.service;

import com.mealmove.authorization.enums.OtpChannel;

import java.util.UUID;

public interface OtpService {
    void sendCode(UUID userId, OtpChannel channel);
    void verify(UUID userId, OtpChannel channel, String code);
}