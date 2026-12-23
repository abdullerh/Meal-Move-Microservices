package com.mealmove.payment.localtest;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Dedicated filter chain for the paystack-local profile: matches ONLY {@code /paystack-fake/**}
 * and runs without the OAuth2 resource server, so the Paystack bearer header doesn't get
 * parsed as a JWT. Inert outside the profile. Registered at the highest precedence so it
 * wins over the main chain for these paths.
 */
@Profile("paystack-local")
@Configuration
public class PaystackFakeSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain paystackFakeFilterChain(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/paystack-fake/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .anonymous(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                .build();
    }
}
