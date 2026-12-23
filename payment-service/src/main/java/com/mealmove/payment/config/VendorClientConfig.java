package com.mealmove.payment.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

/**
 * Builds the vendor-service {@link RestClient} used by payment-service's ownership check.
 * The caller's own bearer is forwarded on each call, no service credentials.
 */
@Configuration
public class VendorClientConfig {

    @Bean
    public RestClient vendorServiceRestClient(RestClient.Builder builder,
                                              @Value("${mealmove.vendor-service-url}") String baseUrl,
                                              VendorClientProperties properties) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }
}
