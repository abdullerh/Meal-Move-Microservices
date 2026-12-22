package com.mealmove.order.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.mealmove.order.service.OrderValidationException;
import com.mealmove.order.service.UpstreamUnavailableException;
import java.net.ConnectException;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

class VendorManagementClientTest {

    private static final UUID RID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final String RESTAURANT_URL = "http://vendor/api/v1/restaurants/" + RID;
    private static final String MENU_URL = RESTAURANT_URL + "/menu/items";
    private static final String STAFF_URL = RESTAURANT_URL + "/staff/me";

    MockRestServiceServer server;
    VendorManagementClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://vendor");
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient rest = builder.build();

        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(1)
                .delay(Duration.ofMillis(1)) // keep tests fast
                .includes(HttpServerErrorException.class, ResourceAccessException.class)
                .excludes(UpstreamUnavailableException.class, OrderValidationException.class)
                .build();
        client = new VendorManagementClient(rest, new RetryTemplate(policy));
    }

    @Test
    void fetchRestaurantReturnsSnapshotOn200() {
        server.expect(ExpectedCount.once(), requestTo(RESTAURANT_URL))
                .andRespond(withSuccess("""
                        {"id":"%s","open":true,"acceptingOrders":true,
                         "latitude":11.15,"longitude":7.65,"packagingFee":200}
                        """.formatted(RID), MediaType.APPLICATION_JSON));

        RestaurantSnapshot snap = client.fetchRestaurant(RID);

        assertThat(snap.id()).isEqualTo(RID);
        assertThat(snap.acceptingOrders()).isTrue();
        server.verify();
    }

    @Test
    void fetchRestaurant404SurfacesRestaurantDoesNotExist() {
        server.expect(ExpectedCount.once(), requestTo(RESTAURANT_URL))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> client.fetchRestaurant(RID))
                .isInstanceOf(OrderValidationException.class)
                .hasMessage("This restaurant doesn't exist");
        server.verify();
    }

    @Test
    void fetchRestaurant500ThenSuccessSucceedsAfterOneRetry() {
        server.expect(ExpectedCount.once(), requestTo(RESTAURANT_URL))
                .andRespond(withServerError());
        server.expect(ExpectedCount.once(), requestTo(RESTAURANT_URL))
                .andRespond(withSuccess("""
                        {"id":"%s","open":true,"acceptingOrders":true,
                         "latitude":11.15,"longitude":7.65,"packagingFee":200}
                        """.formatted(RID), MediaType.APPLICATION_JSON));

        RestaurantSnapshot snap = client.fetchRestaurant(RID);

        assertThat(snap.id()).isEqualTo(RID);
        server.verify();
    }

    @Test
    void fetchRestaurant500TwiceGivesUpWithUpstreamUnavailable() {
        server.expect(ExpectedCount.twice(), requestTo(RESTAURANT_URL))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.fetchRestaurant(RID))
                .isInstanceOf(UpstreamUnavailableException.class);
        server.verify();
    }

    @Test
    void fetchRestaurantConnectRefusedThenSuccessRetriesAndReturns() {
        server.expect(ExpectedCount.once(), requestTo(RESTAURANT_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("connect refused", new ConnectException("refused"));
                });
        server.expect(ExpectedCount.once(), requestTo(RESTAURANT_URL))
                .andRespond(withSuccess("""
                        {"id":"%s","open":true,"acceptingOrders":true,
                         "latitude":11.15,"longitude":7.65,"packagingFee":200}
                        """.formatted(RID), MediaType.APPLICATION_JSON));

        RestaurantSnapshot snap = client.fetchRestaurant(RID);

        assertThat(snap.id()).isEqualTo(RID);
        server.verify();
    }

    @Test
    void fetchMenuItems404AlsoSurfacesRestaurantDoesNotExist() {
        server.expect(ExpectedCount.once(), requestTo(MENU_URL))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> client.fetchMenuItems(RID))
                .isInstanceOf(OrderValidationException.class)
                .hasMessage("This restaurant doesn't exist");
        server.verify();
    }

    @Test
    void isCallerStaff403ReadsAsFalse() {
        server.expect(ExpectedCount.once(), requestTo(STAFF_URL))
                .andExpect(header("Authorization", "Bearer tok"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThat(client.isCallerStaffAt("Bearer tok", RID)).isFalse();
        server.verify();
    }

    @Test
    void isCallerStaff404ReadsAsFalse() {
        server.expect(ExpectedCount.once(), requestTo(STAFF_URL))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.isCallerStaffAt("Bearer tok", RID)).isFalse();
        server.verify();
    }

    @Test
    void isCallerStaff500AfterRetrySurfacesUpstreamUnavailableNeverNotStaff() {
        server.expect(ExpectedCount.twice(), requestTo(STAFF_URL))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.isCallerStaffAt("Bearer tok", RID))
                .isInstanceOf(UpstreamUnavailableException.class);
        server.verify();
    }
}
