package com.mealmove.payment.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

/**
 * Builds the order-service {@link RestClient} with explicit connect/read timeouts, so an
 * order-service hiccup fails fast instead of eating our budget.
 *
 * <h2>Time budget vs the gateway</h2>
 * The gateway's payments route has a 10s overall timeout (see
 * gateway/application.yml). Initialize does ONE order-service call before we spend the
 * remaining budget on Paystack initialize. With {@code connect=2s} and {@code read=6s},
 * one call's worst case is {@code 2 + 6 = 8s} - but a sane order-service response is
 * ~50ms, so the typical initialize finishes well under the gateway cap even after we
 * then call Paystack. If these numbers change, re-check the math.
 */
@Configuration
public class OrderClientConfig {

    /**
     * Builds from the auto-configured {@link RestClient.Builder} so Micrometer Tracing's
     * interceptor is wired in and {@code traceparent} is forwarded.
     */
    @Bean
    public RestClient orderServiceRestClient(RestClient.Builder builder,
                                              @Value("${mealmove.order-service-url}") String baseUrl,
                                              OrderClientProperties properties) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }
}
