// ===== service/AuthService.java =====
package com.mealmove.authorization.service;

import com.mealmove.authorization.dto.response.AuthResponse;
import com.mealmove.authorization.dto.ClientInfo;
import com.mealmove.authorization.dto.request.LoginRequest;
import com.mealmove.authorization.dto.request.RegisterRequest;

public interface AuthService {
    AuthResponse register(RegisterRequest request, ClientInfo client);
    AuthResponse login(LoginRequest request, ClientInfo client);
    AuthResponse refresh(String refreshToken, ClientInfo client);
    void logout(String refreshToken);
}