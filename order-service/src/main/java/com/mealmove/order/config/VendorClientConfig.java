package com.mealmove.order.config;

import com.mealmove.order.service.OrderValidationException;
import com.mealmove.order.service.UpstreamUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Wires the vendor-service {@link RestClient} with explicit connect/read timeouts and the
 * {@link RetryTemplate} the client uses to retry transient failures.
 *
 * <h2>Time budget vs the gateway</h2>
 * The gateway's order route has a 6s overall timeout. Order creation does TWO vendor calls
 * (restaurant + menu). With {@code connect=1s} and {@code read=2s}, one call's worst case is:
 * <ul>
 *   <li>connect refused / connect timeout (retryable): 1s + 200ms backoff + 1s = 2.2s</li>
 *   <li>read timeout (not retried, see below): 2s</li>
 *   <li>5xx (retryable): essentially instant + 200ms + instant</li>
 * </ul>
 * Two calls back-to-back fit under ~4.4s, which stays inside the gateway's 6s cap with
 * room to spare. If these numbers move, re-check the math.
 *
 * <h2>Retry choices</h2>
 * One retry only - this service runs single-instance today, so more retries just prolong
 * a bad situation. Retry covers (a) 5xx, {@link HttpServerErrorException}, and (b) connect
 * failures ({@link java.net.http.HttpConnectTimeoutException} and
 * {@link java.net.ConnectException}, both surfaced as {@link ResourceAccessException}).
 * A READ timeout is NOT retried - the upstream already received the request and is just
 * slow, so retrying would risk a duplicate and still miss the 6s budget. The policy itself
 * accepts {@code ResourceAccessException} broadly; the client inspects the cause and fails
 * read timeouts fast as {@link com.mealmove.order.service.UpstreamUnavailableException}.
 */
@Configuration
public class VendorClientConfig {

    /**
     * Builds from the AUTO-CONFIGURED {@link RestClient.Builder} bean so Micrometer Tracing's
     * interceptor is pre-wired: the outbound {@code traceparent} header is written on every
     * vendor call. The static {@code RestClient.builder()} would skip that instrumentation
     * and break trace propagation to vendor-service.
     */
    @Bean
    public RestClient vendorRestClient(RestClient.Builder builder,
                                        @Value("${mealmove.vendor-service-url}") String baseUrl,
                                        VendorClientProperties properties) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        return builder
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    /**
     * One retry (two attempts total) on 5xx and connection failures; no retry on 4xx or
     * read timeouts. The {@code excludes} list is load-bearing: Framework 7's exception
     * filter walks the CAUSE CHAIN, so a domain exception that wraps a ResourceAccessException
     * would otherwise still count as retryable. Listing our terminal exceptions explicitly
     * stops that walk and gives us single-attempt semantics for read timeouts and validation
     * errors.
     */
    @Bean
    public RetryTemplate vendorRetryTemplate() {
        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(1)
                .delay(Duration.ofMillis(200))
                .includes(HttpServerErrorException.class, ResourceAccessException.class)
                .excludes(UpstreamUnavailableException.class, OrderValidationException.class)
                .build();
        return new RetryTemplate(policy);
    }
}
