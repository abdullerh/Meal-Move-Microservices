// ===== dto/AuthResponse.java =====
package com.mealmove.authorization.dto.response;

import com.mealmove.authorization.enums.UserStatus;
import com.mealmove.authorization.model.User;

import java.util.Set;
import java.util.UUID;

public record AuthResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        UserSummary user) {

    public record UserSummary(UUID id, String email, String phone, String fullName,
                              UserStatus status, Set<String> roles) {

        public static UserSummary from(User user) {
            return new UserSummary(user.getId(), user.getEmail(), user.getPhone(),
                    user.getFullName(), user.getStatus(), user.getRoleNames());
        }
    }
}