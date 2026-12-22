// ===== dto/ClientInfo.java =====
package com.mealmove.authorization.dto;

import jakarta.servlet.http.HttpServletRequest;

public record ClientInfo(String ipAddress, String userAgent) {

    public static ClientInfo from(HttpServletRequest request) {
        return new ClientInfo(truncate(request.getRemoteAddr(), 45),
                truncate(request.getHeader("User-Agent"), 300));
    }

    private static String truncate(String value, int max) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}