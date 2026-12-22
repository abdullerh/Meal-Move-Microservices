package com.mealmove.order.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import java.io.IOException;

/**
 * Caches the raw body of POST /api/v1/orders so the create endpoint can both let Spring
 * deserialize the JSON and SHA-256 the untouched bytes for idempotency hashing. Scoped
 * narrowly so other endpoints are unaffected.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestBodyCachingFilter extends OncePerRequestFilter {
    /** Enough for any realistic order payload; a bigger body would be rejected elsewhere. */
    private static final int CACHE_LIMIT_BYTES = 256 * 1024;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equalsIgnoreCase(request.getMethod()) && "/api/v1/orders".equals(request.getRequestURI())) {
            chain.doFilter(new ContentCachingRequestWrapper(request, CACHE_LIMIT_BYTES), response);
        } else {
            chain.doFilter(request, response);
        }
    }
}
