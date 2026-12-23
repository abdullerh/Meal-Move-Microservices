package com.mealmove.payment.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

/**
 * Builds the Paystack {@link RestClient} with {@code Authorization: Bearer <secret>} already
 * set, so no other class ever needs to touch the secret.
 *
 * <h2>Time budget vs the gateway</h2>
 * Gateway payments route = 10s. Initialize does one order-service call (worst-case ~8s
 * budget - see OrderClientConfig) and then this Paystack call. With {@code connect=2s}
 * and {@code read=6s}, Paystack's worst case is 8s on its own, so we can only afford it
 * when the order-service call was healthy. A sane Paystack test-mode call is a few hundred
 * milliseconds. On timeout the controller turns {@link java.net.http.HttpConnectTimeoutException}
 * or {@link org.springframework.web.client.ResourceAccessException} into a 503
 * {@code PAYMENT_PROVIDER_UNAVAILABLE}.
 *
 * <p>This client is used from ALL Paystack call sites (initialize, verify, refund) so the
 * bearer is set in one place and no other class needs the secret.
 */
@Configuration
public class PaystackClientConfig {

    @Bean
    public RestClient paystackRestClient(RestClient.Builder builder, PaystackProperties properties) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        return builder
                .baseUrl(properties.baseUrl())
                .defaultHeader("Authorization", "Bearer " + properties.secretKey())
                .defaultHeader("Content-Type", "application/json")
                .requestFactory(factory)
                .build();
    }
}
