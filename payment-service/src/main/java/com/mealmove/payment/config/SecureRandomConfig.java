package com.mealmove.payment.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.SecureRandom;

@Configuration
public class SecureRandomConfig {

    /** One strong source for every code/token generator in payment-service. */
    @Bean
    public SecureRandom secureRandom() {
        return new SecureRandom();
    }
}
