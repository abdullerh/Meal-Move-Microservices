// ===== service/TokenService.java =====
package com.mealmove.authorization.service;

import com.mealmove.authorization.dto.response.AuthResponse;
import com.mealmove.authorization.dto.ClientInfo;
import com.mealmove.authorization.enums.RevocationReason;
import com.mealmove.authorization.model.User;

import java.util.UUID;

public interface TokenService {
    AuthResponse issueSession(User user, ClientInfo client);
    AuthResponse rotate(String rawRefreshToken, ClientInfo client);
    void revokeSession(String rawRefreshToken);
    void revokeAllForUser(UUID userId, RevocationReason reason);
}