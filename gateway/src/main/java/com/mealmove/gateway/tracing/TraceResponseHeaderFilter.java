package com.mealmove.gateway.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Gateway-side {@code X-Trace-Id}: ONLY written if the response doesn't already carry one.
 * Three cases through port 8080 end up with exactly one header:
 * <ul>
 *   <li>Proxied success (e.g. 201 order) - backend set its own X-Trace-Id; Spring Cloud
 *       Gateway MVC's {@code ProxyExchange} copies that header through, so when this filter
 *       runs AFTER {@code chain.doFilter} returns, {@code containsHeader} is true → skip.</li>
 *   <li>Gateway-generated 401 (missing/bad JWT) - Security rejects before the proxy runs, so
 *       no backend header was added → this filter writes the gateway's own traceId.</li>
 *   <li>Fallback 503 - CircuitBreaker forwards to the in-gateway {@code /fallback/*}
 *       controller; no backend header → this filter writes the gateway's traceId.</li>
 * </ul>
 *
 * <p>Order: Boot 4.1's {@code WebMvcObservationAutoConfiguration} registers
 * {@code ServerHttpObservationFilter} at {@code Ordered.HIGHEST_PRECEDENCE + 1}. Running at
 * {@code +2} puts this filter inside the observation scope so {@code tracer.currentSpan()}
 * is non-null while we still own the response.
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
@Component
public class TraceResponseHeaderFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Trace-Id";

    private final Tracer tracer;

    public TraceResponseHeaderFilter(Tracer tracer) { this.tracer = tracer; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                     FilterChain chain) throws ServletException, IOException {
        chain.doFilter(request, response);
        if (response.containsHeader(HEADER)) return;
        Span span = tracer.currentSpan();
        if (span != null) {
            response.setHeader(HEADER, span.context().traceId());
        }
    }
}
