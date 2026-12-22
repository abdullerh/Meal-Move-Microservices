package com.mealmove.authorization.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Writes {@code X-Trace-Id} on every response when a span is active. See order-service's copy
 * for the rationale; the order ({@code HIGHEST_PRECEDENCE + 2}) sits one slot past Boot's
 * {@code ServerHttpObservationFilter} (registered at {@code HIGHEST_PRECEDENCE + 1}).
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
@Component
@RequiredArgsConstructor
public class TraceResponseHeaderFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Trace-Id";

    private final Tracer tracer;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                     FilterChain chain) throws ServletException, IOException {
        Span span = tracer.currentSpan();
        if (span != null && !response.containsHeader(HEADER)) {
            response.setHeader(HEADER, span.context().traceId());
        }
        chain.doFilter(request, response);
    }
}
