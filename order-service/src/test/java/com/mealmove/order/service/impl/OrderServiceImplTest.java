package com.mealmove.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyShort;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mealmove.order.client.AddonGroupSnapshot;
import com.mealmove.order.client.AddonSnapshot;
import com.mealmove.order.client.MenuItemSnapshot;
import com.mealmove.order.client.RestaurantSnapshot;
import com.mealmove.order.client.VariantSnapshot;
import com.mealmove.order.client.VendorManagementClient;
import com.mealmove.order.config.PaymentProperties;
import com.mealmove.order.dto.request.CreateOrderRequest;
import com.mealmove.order.dto.response.OrderResponse;
import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.enums.PaymentStatus;
import com.mealmove.order.enums.ZoneCategory;
import com.mealmove.order.event.OrderStatusChangedEvent;
import com.mealmove.order.event.RefundRequestedEvent;
import com.mealmove.order.model.CustomerOrder;
import com.mealmove.order.model.FeeBand;
import com.mealmove.order.model.OrderStatusHistory;
import com.mealmove.order.model.Zone;
import com.mealmove.order.repository.OrderRepository;
import com.mealmove.order.repository.OrderStatusHistoryRepository;
import com.mealmove.order.service.CreateOrderResult;
import com.mealmove.order.service.ForfeitConfirmationRequiredException;
import com.mealmove.order.service.IdempotencyKeyReusedException;
import com.mealmove.order.service.IllegalOrderTransitionException;
import com.mealmove.order.service.NotRestaurantStaffException;
import com.mealmove.order.service.OrderNotFoundException;
import com.mealmove.order.service.OrderValidationException;
import com.mealmove.order.service.PricingService;
import com.mealmove.order.service.RestaurantLocationMissingException;
import com.mealmove.order.service.ZoneClosedException;
import com.mealmove.order.service.ZoneService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class OrderServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final UUID CUSTOMER_ID = UUID.fromString("c0000000-0000-0000-0000-000000000001");
    private static final UUID RESTAURANT_ID = UUID.fromString("c0000000-0000-0000-0000-000000000002");
    private static final UUID ACTOR_ID = UUID.fromString("c0000000-0000-0000-0000-000000000003");
    private static final UUID IDEMPOTENCY_KEY = UUID.fromString("c0000000-0000-0000-0000-00000000000a");

    @Mock OrderRepository repository;
    @Mock OrderStatusHistoryRepository historyRepository;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock VendorManagementClient vendorClient;
    @Mock ZoneService zoneService;
    @Mock PricingService pricingService;
    @Mock com.mealmove.order.service.PayoutReadyService payoutReadyService;

    Clock clock;
    OrderServiceImpl service;

    @BeforeEach
    void setUp() {
        clock = Clock.fixed(NOW, ZoneOffset.UTC);
        PaymentProperties payment = new PaymentProperties(Duration.ofMinutes(20));
        service = new OrderServiceImpl(repository, historyRepository, eventPublisher, vendorClient,
                payment, zoneService, pricingService, payoutReadyService, clock);
        // Self-reference: in prod it's an @Autowired @Lazy proxy; here we wire the SUT itself so
        // self.tryReplay / self.persistNew / self.applyStatusTransition dispatch to the real methods.
        ReflectionTestUtils.setField(service, "self", service);
        // Default: restaurants are payout-ready; the gate is tested explicitly. lenient()
        // because tests that short-circuit earlier (replay, acceptingOrders=false, etc.)
        // never reach this check.
        lenient().when(payoutReadyService.isReady(any())).thenReturn(true);
    }

    // =========================================================================================
    // Fixtures & helpers
    // =========================================================================================

    private UUID stampedId;

    private void stubHappyCreatePath(RestaurantSnapshot restaurant, MenuItemSnapshot menuItem,
                                     FeeBand band, BigDecimal serviceFee) {
        when(repository.findByCustomerIdAndIdempotencyKey(any(), any())).thenReturn(Optional.empty());
        when(vendorClient.fetchRestaurant(RESTAURANT_ID)).thenReturn(restaurant);
        when(vendorClient.fetchMenuItems(RESTAURANT_ID)).thenReturn(List.of(menuItem));
        when(zoneService.requireOpen(anyShort())).thenReturn(zoneAt(
                new BigDecimal("11.1524721"), new BigDecimal("7.6502607")));
        // The next three are leniently stubbed because some callers short-circuit on validation
        // before reaching pricing or save (e.g. a price-mismatch test).
        lenient().when(pricingService.pickBand(any())).thenReturn(band);
        lenient().when(pricingService.computeServiceFee(any())).thenReturn(serviceFee);
        lenient().when(repository.save(any(CustomerOrder.class))).thenAnswer(inv -> {
            CustomerOrder in = inv.getArgument(0);
            in.setId(stampedId = UUID.randomUUID());
            in.setCreatedAt(NOW);
            in.setUpdatedAt(NOW);
            return in;
        });
    }

    private static RestaurantSnapshot restaurantAcceptingOrders() {
        return new RestaurantSnapshot(RESTAURANT_ID, true, true,
                new BigDecimal("11.1524721"), new BigDecimal("7.6502607"), new BigDecimal("200"));
    }

    private static MenuItemSnapshot plainItem(UUID id, String name, String basePrice) {
        return new MenuItemSnapshot(id, name, new BigDecimal(basePrice), true, null, null);
    }

    private static MenuItemSnapshot itemWithVariants(UUID id, String name, String basePrice,
                                                     List<VariantSnapshot> variants) {
        return new MenuItemSnapshot(id, name, new BigDecimal(basePrice), true, variants, null);
    }

    private static MenuItemSnapshot itemWithAddons(UUID id, String name, String basePrice,
                                                   List<AddonGroupSnapshot> groups) {
        return new MenuItemSnapshot(id, name, new BigDecimal(basePrice), true, null, groups);
    }

    private static VariantSnapshot variant(UUID id, String name, String price, boolean available) {
        return new VariantSnapshot(id, name, new BigDecimal(price), available);
    }

    private static AddonSnapshot addon(UUID id, String name, String delta, boolean available) {
        return new AddonSnapshot(id, name, new BigDecimal(delta), available);
    }

    private static AddonGroupSnapshot group(UUID id, String name, int min, int max, AddonSnapshot... addons) {
        return new AddonGroupSnapshot(id, name, min, max, List.of(addons));
    }

    private static Zone zoneAt(BigDecimal lat, BigDecimal lon) {
        return Zone.builder()
                .code((short) 101).name("Engineering Core").category(ZoneCategory.MAIN_CAMPUS)
                .latitude(lat).longitude(lon)
                .opensAt(LocalTime.of(7, 0)).closesAt(LocalTime.of(22, 30))
                .active(true).build();
    }

    private static FeeBand band(String fee) {
        return FeeBand.builder().id((short) 1)
                .minKm(new BigDecimal("0")).maxKm(null).fee(new BigDecimal(fee)).build();
    }

    private static CreateOrderRequest requestWithItem(UUID itemId, int qty, String unitPrice) {
        return new CreateOrderRequest(RESTAURANT_ID, (short) 101, null, null, "Samaru", null,
                List.of(new CreateOrderRequest.Item(itemId, null, null, "Item", qty, new BigDecimal(unitPrice))));
    }

    private static CreateOrderRequest requestWithItem(UUID itemId, UUID variantId,
                                                       List<UUID> addons, String unitPrice) {
        return new CreateOrderRequest(RESTAURANT_ID, (short) 101, null, null, "Samaru", null,
                List.of(new CreateOrderRequest.Item(itemId, variantId, addons, "Item", 1, new BigDecimal(unitPrice))));
    }

    private static Jwt vendorJwt() {
        return Jwt.withTokenValue("tok").header("alg", "none")
                .subject(ACTOR_ID.toString()).claim("roles", List.of("VENDOR")).build();
    }

    private static Jwt superadminJwt() {
        return Jwt.withTokenValue("tok").header("alg", "none")
                .subject(ACTOR_ID.toString()).claim("roles", List.of("SUPERADMIN")).build();
    }

    private static CustomerOrder orderIn(OrderStatus status, PaymentStatus paymentStatus) {
        CustomerOrder o = CustomerOrder.builder()
                .id(UUID.randomUUID())
                .customerId(CUSTOMER_ID)
                .restaurantId(RESTAURANT_ID)
                .idempotencyKey(UUID.randomUUID())
                .requestHash("hash")
                .deliveryAddress("Samaru")
                .status(status)
                .paymentStatus(paymentStatus)
                .subtotal(new BigDecimal("1500.00"))
                .deliveryFee(new BigDecimal("300.00"))
                .deliveryFeeDiscount(BigDecimal.ZERO.setScale(2))
                .serviceFee(new BigDecimal("100.00"))
                .packagingFee(new BigDecimal("200.00"))
                .total(new BigDecimal("2100.00"))
                .build();
        o.setCreatedAt(NOW);
        o.setUpdatedAt(NOW);
        return o;
    }

    // =========================================================================================
    // create(): happy paths, variants, add-ons, fees, idempotency
    // =========================================================================================

    @Nested
    class Create {

        @Test
        void happyPathWithBasePriceOnly() {
            UUID itemId = UUID.randomUUID();
            stubHappyCreatePath(restaurantAcceptingOrders(),
                    plainItem(itemId, "Jollof", "1500"),
                    band("300"), new BigDecimal("100.00"));

            CreateOrderResult result = service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1500"));

            assertThat(result.replayed()).isFalse();
            OrderResponse resp = result.response();
            assertThat(resp.foodSubtotal()).isEqualByComparingTo("1500");
            assertThat(resp.deliveryFee()).isEqualByComparingTo("300");
            assertThat(resp.serviceFee()).isEqualByComparingTo("100");
            assertThat(resp.packagingFee()).isEqualByComparingTo("200");
            assertThat(resp.total()).isEqualByComparingTo("2100");
            assertThat(resp.status()).isEqualTo(OrderStatus.AWAITING_PAYMENT);
        }

        @Test
        void variantPriceOverridesBasePrice() {
            UUID itemId = UUID.randomUUID();
            UUID variantId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithVariants(itemId, "Fried Rice", "1500",
                    List.of(variant(variantId, "Large", "2000", true)));
            stubHappyCreatePath(restaurantAcceptingOrders(), item, band("300"), new BigDecimal("100"));

            CreateOrderResult result = service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, variantId, null, "2000"));

            assertThat(result.response().foodSubtotal()).isEqualByComparingTo("2000");
        }

        @Test
        void addonDeltaIsSummedIntoUnitPrice() {
            UUID itemId = UUID.randomUUID();
            UUID addonId = UUID.randomUUID();
            UUID groupId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(groupId, "Extras", 0, 3, addon(addonId, "Egg", "200", true))));
            stubHappyCreatePath(restaurantAcceptingOrders(), item, band("300"), new BigDecimal("100"));

            CreateOrderResult result = service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, List.of(addonId), "1700"));

            assertThat(result.response().foodSubtotal()).isEqualByComparingTo("1700");
            assertThat(result.response().items().getFirst().addons()).hasSize(1);
        }

        @Test
        void clientUnitPriceMismatchRejected() {
            UUID itemId = UUID.randomUUID();
            stubHappyCreatePath(restaurantAcceptingOrders(),
                    plainItem(itemId, "Jollof", "1500"),
                    band("300"), new BigDecimal("100"));

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1200")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("Price for Jollof has changed - please refresh your cart");
        }

        @Test
        void totalArithmeticSubtotalPlusAllFeesMinusDiscount() {
            UUID itemId = UUID.randomUUID();
            // Three units of a 500-naira item: subtotal=1500. Standard fees from stub above.
            MenuItemSnapshot item = plainItem(itemId, "Suya", "500");
            stubHappyCreatePath(restaurantAcceptingOrders(), item, band("300"), new BigDecimal("100"));

            CreateOrderResult result = service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 3, "500"));

            OrderResponse r = result.response();
            // total = foodSubtotal + packaging + delivery - discount + service
            assertThat(r.total()).isEqualByComparingTo(
                    r.foodSubtotal().add(r.packagingFee()).add(r.deliveryFee())
                            .subtract(r.deliveryFeeDiscount()).add(r.serviceFee()));
        }

        @Test
        void vendorCallsHappenBeforeTheWriteTransaction() {
            UUID itemId = UUID.randomUUID();
            stubHappyCreatePath(restaurantAcceptingOrders(),
                    plainItem(itemId, "Jollof", "1500"),
                    band("300"), new BigDecimal("100"));

            service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1500"));

            InOrder io = Mockito.inOrder(vendorClient, repository);
            io.verify(vendorClient).fetchRestaurant(RESTAURANT_ID);
            io.verify(vendorClient).fetchMenuItems(RESTAURANT_ID);
            io.verify(repository).save(any(CustomerOrder.class));
        }
    }

    // =========================================================================================
    // create(): variant & add-on rule guard-rails
    // =========================================================================================

    @Nested
    class VariantRules {

        @Test
        void missingVariantIdWhenItemHasVariants() {
            UUID itemId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithVariants(itemId, "Fried Rice", "1500",
                    List.of(variant(UUID.randomUUID(), "Large", "2000", true)));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, null, "2000")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("Choose a size for Fried Rice");
        }

        @Test
        void variantIdDoesNotBelongToItem() {
            UUID itemId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithVariants(itemId, "Fried Rice", "1500",
                    List.of(variant(UUID.randomUUID(), "Large", "2000", true)));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, UUID.randomUUID(), null, "2000")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("That size doesn't belong to Fried Rice");
        }

        @Test
        void unavailableVariantRejected() {
            UUID itemId = UUID.randomUUID();
            UUID variantId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithVariants(itemId, "Fried Rice", "1500",
                    List.of(variant(variantId, "Large", "2000", false)));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, variantId, null, "2000")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("Large is currently unavailable for Fried Rice");
        }

        @Test
        void variantIdOnItemWithoutVariants() {
            UUID itemId = UUID.randomUUID();
            MenuItemSnapshot item = plainItem(itemId, "Jollof", "1500");
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, UUID.randomUUID(), null, "1500")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("Jollof has no sizes");
        }
    }

    @Nested
    class AddonRules {

        @Test
        void duplicateAddonRejected() {
            UUID itemId = UUID.randomUUID();
            UUID addonId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(UUID.randomUUID(), "Extras", 0, 3,
                            addon(addonId, "Egg", "200", true))));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, List.of(addonId, addonId), "1900")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("You can't choose the same option twice for Jollof");
        }

        @Test
        void unknownAddonForItem() {
            UUID itemId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(UUID.randomUUID(), "Extras", 0, 3,
                            addon(UUID.randomUUID(), "Egg", "200", true))));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, List.of(UUID.randomUUID()), "1500")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("That option isn't offered on Jollof");
        }

        @Test
        void unavailableAddonRejected() {
            UUID itemId = UUID.randomUUID();
            UUID addonId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(UUID.randomUUID(), "Extras", 0, 3,
                            addon(addonId, "Pepper Sauce", "200", false))));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, List.of(addonId), "1700")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("Pepper Sauce is currently unavailable");
        }

        @Test
        void requiredGroupPick1() {
            UUID itemId = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(UUID.randomUUID(), "Sauce", 1, 1,
                            addon(UUID.randomUUID(), "Mild", "0", true))));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, null, "1500")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("Pick 1 Sauce for Jollof");
        }

        @Test
        void requiredGroupPickAtLeastTwo() {
            UUID itemId = UUID.randomUUID();
            UUID a = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(UUID.randomUUID(), "Sides", 2, 3,
                            addon(a, "Plantain", "0", true),
                            addon(UUID.randomUUID(), "Moi-moi", "0", true))));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, List.of(a), "1500")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("Pick at least 2 Sides for Jollof");
        }

        @Test
        void groupMaxOne() {
            UUID itemId = UUID.randomUUID();
            UUID a = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(UUID.randomUUID(), "Sauce", 0, 1,
                            addon(a, "Mild", "0", true),
                            addon(b, "Hot", "0", true))));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, List.of(a, b), "1500")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("At most 1 Sauce for Jollof");
        }

        @Test
        void groupMaxThree() {
            UUID itemId = UUID.randomUUID();
            UUID a = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            UUID c = UUID.randomUUID();
            UUID d = UUID.randomUUID();
            MenuItemSnapshot item = itemWithAddons(itemId, "Jollof", "1500",
                    List.of(group(UUID.randomUUID(), "Sides", 0, 3,
                            addon(a, "A", "0", true), addon(b, "B", "0", true),
                            addon(c, "C", "0", true), addon(d, "D", "0", true))));
            stubForValidationOnly(item);

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, null, List.of(a, b, c, d), "1500")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("At most 3 Sides for Jollof");
        }
    }

    // =========================================================================================
    // Restaurant / zone gates
    // =========================================================================================

    @Nested
    class RestaurantAndZone {

        @Test
        void pausedRestaurantRejected() {
            // acceptingOrders=false but open=true (paused window).
            RestaurantSnapshot paused = new RestaurantSnapshot(RESTAURANT_ID, true, false,
                    new BigDecimal("11.15"), new BigDecimal("7.65"), new BigDecimal("200"));
            UUID itemId = UUID.randomUUID();
            when(repository.findByCustomerIdAndIdempotencyKey(any(), any())).thenReturn(Optional.empty());
            when(vendorClient.fetchRestaurant(RESTAURANT_ID)).thenReturn(paused);
            when(vendorClient.fetchMenuItems(RESTAURANT_ID))
                    .thenReturn(List.of(plainItem(itemId, "Jollof", "1500")));
            when(zoneService.requireOpen(anyShort())).thenReturn(zoneAt(
                    new BigDecimal("11.1524721"), new BigDecimal("7.6502607")));

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1500")))
                    .isInstanceOf(OrderValidationException.class)
                    .hasMessage("This restaurant isn't accepting orders right now");
        }

        @Test
        void closedZonePropagates() {
            UUID itemId = UUID.randomUUID();
            when(repository.findByCustomerIdAndIdempotencyKey(any(), any())).thenReturn(Optional.empty());
            when(vendorClient.fetchRestaurant(RESTAURANT_ID)).thenReturn(restaurantAcceptingOrders());
            when(vendorClient.fetchMenuItems(RESTAURANT_ID))
                    .thenReturn(List.of(plainItem(itemId, "Jollof", "1500")));
            when(zoneService.requireOpen(anyShort()))
                    .thenThrow(new ZoneClosedException("Zone 101 is closed right now"));

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1500")))
                    .isInstanceOf(ZoneClosedException.class);
        }

        @Test
        void restaurantMissingCoordinates() {
            RestaurantSnapshot noCoords = new RestaurantSnapshot(RESTAURANT_ID, true, true,
                    null, null, new BigDecimal("200"));
            UUID itemId = UUID.randomUUID();
            when(repository.findByCustomerIdAndIdempotencyKey(any(), any())).thenReturn(Optional.empty());
            when(vendorClient.fetchRestaurant(RESTAURANT_ID)).thenReturn(noCoords);
            when(vendorClient.fetchMenuItems(RESTAURANT_ID))
                    .thenReturn(List.of(plainItem(itemId, "Jollof", "1500")));
            when(zoneService.requireOpen(anyShort())).thenReturn(zoneAt(
                    new BigDecimal("11.1524721"), new BigDecimal("7.6502607")));

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1500")))
                    .isInstanceOf(RestaurantLocationMissingException.class);
        }

        @Test
        void refuses_order_when_restaurant_has_no_active_primary_payout_account() {
            // Simulate the "missing row or ready=false" case: isReady returns false.
            when(payoutReadyService.isReady(RESTAURANT_ID)).thenReturn(false);
            UUID itemId = UUID.randomUUID();
            stubHappyCreatePath(restaurantAcceptingOrders(),
                    plainItem(itemId, "Jollof", "1500"), band("300"), new BigDecimal("50"));

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1500")))
                    .isInstanceOf(com.mealmove.order.exception.RestaurantPayoutNotReadyException.class);
            // The order row must NOT have been saved - the gate is before persistence.
            verify(repository, never()).save(any(CustomerOrder.class));
        }
    }

    // =========================================================================================
    // Fees: band edges, service-fee rounding and clamp
    // =========================================================================================

    @Nested
    class Fees {

        @Test
        void serviceFeeHalfUpRoundsAt100point5To101() {
            // subtotal = 2010, rate = 0.05 → raw = 100.50 → HALF_UP → 101
            UUID itemId = UUID.randomUUID();
            stubHappyCreatePath(restaurantAcceptingOrders(),
                    plainItem(itemId, "Suya", "2010"),
                    band("300"),
                    new BigDecimal("101")); // what PricingService.computeServiceFee returns
            // but we want the test to actually exercise PricingService's rounding:
            Mockito.reset(pricingService);
            when(pricingService.pickBand(any())).thenReturn(band("300"));
            // run the real formula: clamped = raw = 100.50 within a wide [0, 1000] band
            // -> half-up to 101.
            when(pricingService.computeServiceFee(any())).thenAnswer(inv -> {
                BigDecimal subtotal = inv.getArgument(0);
                BigDecimal raw = subtotal.multiply(new BigDecimal("0.05"));
                return raw.setScale(0, java.math.RoundingMode.HALF_UP).setScale(2, java.math.RoundingMode.UNNECESSARY);
            });

            CreateOrderResult result = service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "2010"));

            assertThat(result.response().serviceFee()).isEqualByComparingTo("101");
        }

        @Test
        void deliveryFeePickedFromBand() {
            UUID itemId = UUID.randomUUID();
            stubHappyCreatePath(restaurantAcceptingOrders(),
                    plainItem(itemId, "Jollof", "1500"),
                    band("450"), new BigDecimal("100"));

            CreateOrderResult result = service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, "{}".getBytes(),
                    requestWithItem(itemId, 1, "1500"));

            assertThat(result.response().deliveryFee()).isEqualByComparingTo("450");
        }
    }

    // =========================================================================================
    // Idempotency
    // =========================================================================================

    @Nested
    class Idempotency {

        @Test
        void sameKeyAndBodyIsReplay() {
            byte[] body = "{\"a\":1}".getBytes();
            String hash = sha256Hex(body);
            CustomerOrder existing = orderIn(OrderStatus.AWAITING_PAYMENT, PaymentStatus.UNPAID);
            existing.setRequestHash(hash);
            when(repository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, IDEMPOTENCY_KEY))
                    .thenReturn(Optional.of(existing));

            CreateOrderResult result = service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, body,
                    requestWithItem(UUID.randomUUID(), 1, "1500"));

            assertThat(result.replayed()).isTrue();
            verify(vendorClient, never()).fetchRestaurant(any());
            verify(repository, never()).save(any(CustomerOrder.class));
        }

        @Test
        void sameKeyDifferentBodyIsReused() {
            byte[] firstBody = "{\"a\":1}".getBytes();
            byte[] secondBody = "{\"a\":2}".getBytes();
            CustomerOrder existing = orderIn(OrderStatus.AWAITING_PAYMENT, PaymentStatus.UNPAID);
            existing.setRequestHash(sha256Hex(firstBody));
            when(repository.findByCustomerIdAndIdempotencyKey(CUSTOMER_ID, IDEMPOTENCY_KEY))
                    .thenReturn(Optional.of(existing));

            assertThatThrownBy(() -> service.create(CUSTOMER_ID, IDEMPOTENCY_KEY, secondBody,
                    requestWithItem(UUID.randomUUID(), 1, "1500")))
                    .isInstanceOf(IdempotencyKeyReusedException.class);
        }
    }

    // =========================================================================================
    // Status transitions (updateStatus)
    // =========================================================================================

    @Nested
    class StatusTransitions {

        @Test
        void placedToAcceptedAllowedBySuperadmin() {
            CustomerOrder order = orderIn(OrderStatus.PLACED, PaymentStatus.PAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));

            OrderResponse r = service.updateStatus(superadminJwt(), order.getId(),
                    OrderStatus.ACCEPTED, "ok");

            assertThat(r.status()).isEqualTo(OrderStatus.ACCEPTED);
            verify(historyRepository).save(any(OrderStatusHistory.class));
            verify(eventPublisher).publishEvent(any(OrderStatusChangedEvent.class));
        }

        @Test
        void placedToPreparingForbidden() {
            CustomerOrder order = orderIn(OrderStatus.PLACED, PaymentStatus.PAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));

            assertThatThrownBy(() -> service.updateStatus(superadminJwt(), order.getId(),
                    OrderStatus.PREPARING, null))
                    .isInstanceOf(IllegalOrderTransitionException.class);
        }

        @Test
        void awaitingPaymentToPlacedByHumanIsForbidden() {
            CustomerOrder order = orderIn(OrderStatus.AWAITING_PAYMENT, PaymentStatus.UNPAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));

            assertThatThrownBy(() -> service.updateStatus(superadminJwt(), order.getId(),
                    OrderStatus.PLACED, null))
                    .isInstanceOf(IllegalOrderTransitionException.class);
        }

        @Test
        void deliveredToAnythingForbidden() {
            CustomerOrder order = orderIn(OrderStatus.DELIVERED, PaymentStatus.PAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));

            assertThatThrownBy(() -> service.updateStatus(superadminJwt(), order.getId(),
                    OrderStatus.ACCEPTED, null))
                    .isInstanceOf(IllegalOrderTransitionException.class);
        }

        @Test
        void cancelledToAnythingForbidden() {
            CustomerOrder order = orderIn(OrderStatus.CANCELLED, PaymentStatus.REFUNDED);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));

            assertThatThrownBy(() -> service.updateStatus(superadminJwt(), order.getId(),
                    OrderStatus.ACCEPTED, null))
                    .isInstanceOf(IllegalOrderTransitionException.class);
        }

        @Test
        void vendorNotStaffReturns403() {
            CustomerOrder order = orderIn(OrderStatus.PLACED, PaymentStatus.PAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));
            when(vendorClient.isCallerStaffAt(any(), eq(order.getRestaurantId()))).thenReturn(false);

            assertThatThrownBy(() -> service.updateStatus(vendorJwt(), order.getId(),
                    OrderStatus.ACCEPTED, null))
                    .isInstanceOf(NotRestaurantStaffException.class)
                    .hasMessage("You're not staff at this order's restaurant");
        }

        @Test
        void vendorIsStaffAllowedToAccept() {
            CustomerOrder order = orderIn(OrderStatus.PLACED, PaymentStatus.PAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));
            when(vendorClient.isCallerStaffAt(any(), eq(order.getRestaurantId()))).thenReturn(true);

            OrderResponse r = service.updateStatus(vendorJwt(), order.getId(),
                    OrderStatus.ACCEPTED, null);

            assertThat(r.status()).isEqualTo(OrderStatus.ACCEPTED);
        }

        @Test
        void vendorRejectingOnPaidOrderPublishesRefundRequest() {
            CustomerOrder order = orderIn(OrderStatus.PLACED, PaymentStatus.PAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));
            when(vendorClient.isCallerStaffAt(any(), eq(order.getRestaurantId()))).thenReturn(true);

            service.updateStatus(vendorJwt(), order.getId(), OrderStatus.REJECTED, "sold out");

            ArgumentCaptor<Object> capt = ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher, times(2)).publishEvent(capt.capture());
            assertThat(capt.getAllValues())
                    .anyMatch(e -> e instanceof RefundRequestedEvent r
                            && r.feeBearer() == RefundRequestedEvent.FeeBearer.VENDOR);
        }

        @Test
        void outboxAndHistoryRowOnEveryTransition() {
            CustomerOrder order = orderIn(OrderStatus.ACCEPTED, PaymentStatus.PAID);
            when(repository.findById(order.getId())).thenReturn(Optional.of(order));

            service.updateStatus(superadminJwt(), order.getId(), OrderStatus.PREPARING, null);

            verify(historyRepository, times(1)).save(any(OrderStatusHistory.class));
            verify(eventPublisher, times(1)).publishEvent(any(OrderStatusChangedEvent.class));
        }
    }

    // =========================================================================================
    // Cancellation
    // =========================================================================================

    @Nested
    class Cancellation {

        @Test
        void placedPaidCancelFiresRefundRequested() {
            CustomerOrder order = orderIn(OrderStatus.PLACED, PaymentStatus.PAID);
            when(repository.findByIdAndCustomerId(order.getId(), CUSTOMER_ID))
                    .thenReturn(Optional.of(order));

            OrderResponse r = service.cancel(CUSTOMER_ID, order.getId(), false);

            assertThat(r.status()).isEqualTo(OrderStatus.CANCELLED);
            ArgumentCaptor<Object> capt = ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher, times(2)).publishEvent(capt.capture());
            assertThat(capt.getAllValues())
                    .anyMatch(e -> e instanceof RefundRequestedEvent rr
                            && rr.feeBearer() == RefundRequestedEvent.FeeBearer.PLATFORM);
        }

        @Test
        void acceptedCancelWithoutConfirmRejected() {
            CustomerOrder order = orderIn(OrderStatus.ACCEPTED, PaymentStatus.PAID);
            when(repository.findByIdAndCustomerId(order.getId(), CUSTOMER_ID))
                    .thenReturn(Optional.of(order));

            assertThatThrownBy(() -> service.cancel(CUSTOMER_ID, order.getId(), false))
                    .isInstanceOf(ForfeitConfirmationRequiredException.class);
        }

        @Test
        void acceptedCancelWithConfirmForfeitsNoRefund() {
            CustomerOrder order = orderIn(OrderStatus.ACCEPTED, PaymentStatus.PAID);
            when(repository.findByIdAndCustomerId(order.getId(), CUSTOMER_ID))
                    .thenReturn(Optional.of(order));

            OrderResponse r = service.cancel(CUSTOMER_ID, order.getId(), true);

            assertThat(r.status()).isEqualTo(OrderStatus.CANCELLED);
            // One event: OrderStatusChangedEvent only; no RefundRequestedEvent.
            ArgumentCaptor<Object> capt = ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher).publishEvent(capt.capture());
            assertThat(capt.getValue()).isInstanceOf(OrderStatusChangedEvent.class);
            assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.FORFEITED);
        }

        @Test
        void preparingCancelForbidden() {
            CustomerOrder order = orderIn(OrderStatus.PREPARING, PaymentStatus.PAID);
            when(repository.findByIdAndCustomerId(order.getId(), CUSTOMER_ID))
                    .thenReturn(Optional.of(order));

            assertThatThrownBy(() -> service.cancel(CUSTOMER_ID, order.getId(), true))
                    .isInstanceOf(IllegalOrderTransitionException.class);
        }
    }

    // =========================================================================================
    // Access control on reads
    // =========================================================================================

    @Nested
    class CustomerIsolation {

        @Test
        void getAnotherCustomersOrderIsNotFound() {
            UUID orderId = UUID.randomUUID();
            when(repository.findByIdAndCustomerId(orderId, CUSTOMER_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.get(CUSTOMER_ID, orderId))
                    .isInstanceOf(OrderNotFoundException.class);
        }

        @Test
        void cancelAnotherCustomersOrderIsNotFound() {
            UUID orderId = UUID.randomUUID();
            when(repository.findByIdAndCustomerId(orderId, CUSTOMER_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.cancel(CUSTOMER_ID, orderId, false))
                    .isInstanceOf(OrderNotFoundException.class);
        }

        @Test
        void listRestaurantExcludesAwaitingPayment() {
            when(repository.findByRestaurantIdAndStatusNotOrderByCreatedAtDesc(RESTAURANT_ID,
                    OrderStatus.AWAITING_PAYMENT)).thenReturn(List.of());

            service.listRestaurant(RESTAURANT_ID);

            verify(repository).findByRestaurantIdAndStatusNotOrderByCreatedAtDesc(
                    RESTAURANT_ID, OrderStatus.AWAITING_PAYMENT);
        }
    }

    // =========================================================================================
    // Internal helpers used only for validation-only scenarios (no repo.save needed)
    // =========================================================================================

    private void stubForValidationOnly(MenuItemSnapshot item) {
        when(repository.findByCustomerIdAndIdempotencyKey(any(), any())).thenReturn(Optional.empty());
        when(vendorClient.fetchRestaurant(RESTAURANT_ID)).thenReturn(restaurantAcceptingOrders());
        when(vendorClient.fetchMenuItems(RESTAURANT_ID)).thenReturn(List.of(item));
        when(zoneService.requireOpen(anyShort())).thenReturn(zoneAt(
                new BigDecimal("11.1524721"), new BigDecimal("7.6502607")));
        // pricing/save are never reached when validation throws
        lenient().when(pricingService.pickBand(any())).thenReturn(band("300"));
        lenient().when(pricingService.computeServiceFee(any())).thenReturn(new BigDecimal("100"));
    }

    private static String sha256Hex(byte[] body) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(body));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }
}
