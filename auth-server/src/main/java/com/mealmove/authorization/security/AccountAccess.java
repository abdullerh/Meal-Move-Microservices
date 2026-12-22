// ===== security/AccountAccess.java =====
package com.mealmove.authorization.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

@Component("accountAccess")
public class AccountAccess {

    public boolean isActive(Authentication authentication) {
        return authentication instanceof JwtAuthenticationToken token
                && "ACTIVE".equals(token.getToken().getClaimAsString("status"));
    }
}