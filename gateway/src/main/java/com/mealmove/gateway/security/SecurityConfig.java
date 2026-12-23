package com.mealmove.gateway.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    private static final String[] PUBLIC_POST = {
            "/api/v1/auth/register",
            "/api/v1/auth/login",
            "/api/v1/auth/refresh",
            "/api/v1/auth/logout",
            "/api/v1/zones/nearest",
            // Paystack sends this with no bearer; payment-service verifies the HMAC itself.
            "/api/v1/payments/webhooks/paystack",
            // "This wasn't me" cancel link opened from an SMS/email. The URL carries a
            // single-use token that is the credential; a stolen login must not be needed to
            // cancel a hold the owner started.
            "/api/v1/payouts/cancel-hold/**"
    };

    private static final String[] PUBLIC_GET = {
            "/.well-known/jwks.json",
            "/actuator/health/**",
            "/api/v1/agreements/**",
            "/api/v1/restaurants/*",
            "/api/v1/restaurants/*/menu/**",
            "/api/v1/zones"
    };

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            JwtAuthenticationConverter jwtAuthenticationConverter) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .anonymous(AbstractHttpConfigurer::disable)   // no token = no Authentication, not an anonymous one
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, PUBLIC_POST).permitAll()
                        .requestMatchers(HttpMethod.GET, PUBLIC_GET).permitAll()
                        // Fee settings sit under /api/v1/admin/payouts/** but are read by
                        // FINANCE (not ADMIN). This narrower rule MUST come before the generic
                        // /api/v1/admin/** rule below; the service itself locks PATCH down to
                        // SUPERADMIN via @PreAuthorize.
                        .requestMatchers("/api/v1/admin/payouts/fees/**")
                                .hasAnyRole("SUPERADMIN", "FINANCE")
                        .requestMatchers("/api/v1/admin/**").hasAnyRole("ADMIN", "SUPERADMIN")
                        .requestMatchers("/fallback/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)));
        return http.build();
    }

    /** Same claim mapping as Auth Server - both must agree on how "roles" becomes an authority. */
    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }
}