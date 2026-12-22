package com.mealmove.notification.config;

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
 * Writes {@code X-Trace-Id: <current traceId>} on every response when a span is active so
 * a user's screenshot can be matched to the logs.
 *
 * <p>Boot 4.1's {@code ServerHttpObservationFilter} is registered at
 * {@code Ordered.HIGHEST_PRECEDENCE + 1}; this filter runs at {@code +2} so it sits inside
 * the observation scope and {@link Tracer#currentSpan()} returns the active span.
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
