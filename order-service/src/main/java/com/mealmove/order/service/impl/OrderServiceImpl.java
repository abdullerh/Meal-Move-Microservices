package com.mealmove.order.service.impl;

import com.mealmove.order.client.AddonGroupSnapshot;
import com.mealmove.order.client.AddonSnapshot;
import com.mealmove.order.client.MenuItemSnapshot;
import com.mealmove.order.client.RestaurantSnapshot;
import com.mealmove.order.client.VariantSnapshot;
import com.mealmove.order.client.VendorManagementClient;
import com.mealmove.order.config.PaymentProperties;
import com.mealmove.order.dto.request.CreateOrderRequest;
import com.mealmove.order.dto.response.OrderResponse;
import com.mealmove.order.dto.response.OrderStatusHistoryResponse;
import com.mealmove.order.enums.ActorRole;
import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.enums.PaymentStatus;
import com.mealmove.order.event.OrderStatusChangedEvent;
import com.mealmove.order.event.RefundRequestedEvent;
import com.mealmove.order.model.CustomerOrder;
import com.mealmove.order.model.FeeBand;
import com.mealmove.order.model.OrderItem;
import com.mealmove.order.model.OrderItemAddon;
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
import com.mealmove.order.service.OrderService;
import com.mealmove.order.service.OrderValidationException;
import com.mealmove.order.service.PricingService;
import com.mealmove.order.service.RestaurantLocationMissingException;
import com.mealmove.order.service.ZoneService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderServiceImpl implements OrderService {

    private final OrderRepository repository;
    private final OrderStatusHistoryRepository historyRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final VendorManagementClient vendorClient;
    private final PaymentProperties paymentProperties;
    private final ZoneService zoneService;
    private final PricingService pricingService;
    private final com.mealmove.order.service.PayoutReadyService payoutReadyService;
    private final Clock clock;
    /** Self-reference so persistNew() goes through the proxy and @Transactional actually applies. */
    @Autowired @Lazy private OrderServiceImpl self;

    @Override
    public CreateOrderResult create(UUID customerId, UUID idempotencyKey, byte[] rawBody, CreateOrderRequest request) {
        String hash = sha256Hex(rawBody);
        Optional<CreateOrderResult> replay = self.tryReplay(customerId, idempotencyKey, hash);
        if (replay.isPresent()) {
            return replay.get();
        }
        // Vendor-service I/O must NOT happen inside the order_db transaction: a slow upstream
        // would hold a DB connection open for seconds. Fetch snapshots first; persistNew then
        // runs a short transaction over data already in memory.
        RestaurantSnapshot restaurant = vendorClient.fetchRestaurant(request.restaurantId());
        List<MenuItemSnapshot> menuItems = vendorClient.fetchMenuItems(request.restaurantId());
        try {
            CustomerOrder saved = self.persistNew(customerId, idempotencyKey, hash, request, restaurant, menuItems);
            return new CreateOrderResult(toResponse(saved), false);
        } catch (DataIntegrityViolationException dup) {
            // Lost the race with a concurrent duplicate. Re-read and treat as a replay.
            return self.tryReplay(customerId, idempotencyKey, hash).orElseThrow(() -> dup);
        }
    }

    /** Reads the existing order (if any) and builds its response within the same transaction so lazy items load. */
    @Transactional(readOnly = true)
    public Optional<CreateOrderResult> tryReplay(UUID customerId, UUID idempotencyKey, String hash) {
        return repository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey)
                .map(existing -> {
                    if (!existing.getRequestHash().equals(hash)) {
                        throw new IdempotencyKeyReusedException(
                                "This Idempotency-Key was used with a different request body");
                    }
                    return new CreateOrderResult(toResponse(existing), true);
                });
    }

    private static String sha256Hex(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    @Transactional
    public CustomerOrder persistNew(UUID customerId, UUID idempotencyKey, String requestHash, CreateOrderRequest request,
                                    RestaurantSnapshot restaurant, List<MenuItemSnapshot> menuItems) {
        // Zone check first: a wrong zone is the cheapest thing to catch and gives the most
        // specific failure. The ZoneService call is one SELECT; no vendor-service hop.
        Zone zone = zoneService.requireOpen(request.zoneCode());

        if (!restaurant.acceptingOrders()) {
            throw new OrderValidationException("This restaurant isn't accepting orders right now");
        }
        if (restaurant.latitude() == null || restaurant.longitude() == null) {
            throw new RestaurantLocationMissingException(
                    "This restaurant hasn't set its coordinates yet; it can't take orders until it does");
        }
        // Payout-ready gate: the restaurant needs an ACTIVE primary payout account. The
        // readiness mirror is populated by payment-service's payout-ready-changed Kafka
        // stream; a missing row counts as not ready (payment-service has never told us
        // anything, usually because the owner hasn't confirmed an account yet).
        if (!payoutReadyService.isReady(request.restaurantId())) {
            throw new com.mealmove.order.exception.RestaurantPayoutNotReadyException(
                    "This restaurant hasn't finished setting up its payout account yet");
        }

        Map<UUID, MenuItemSnapshot> menu = menuItems.stream()
                .collect(Collectors.toMap(MenuItemSnapshot::id, Function.identity()));

        BigDecimal foodSubtotal = BigDecimal.ZERO;
        CustomerOrder order = CustomerOrder.builder()
                .customerId(customerId)
                .restaurantId(request.restaurantId())
                .idempotencyKey(idempotencyKey)
                .requestHash(requestHash)
                .deliveryAddress(request.deliveryAddress())
                .customerNote(request.customerNote())
                .status(OrderStatus.AWAITING_PAYMENT)
                .paymentStatus(PaymentStatus.UNPAID)
                .zoneCode(zone.getCode())
                .zoneName(zone.getName())
                .customerLatitude(request.customerLatitude())
                .customerLongitude(request.customerLongitude())
                .deliveryFeeDiscount(BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY))
                .build();

        for (CreateOrderRequest.Item item : request.items()) {
            MenuItemSnapshot menuItem = menu.get(item.menuItemId());
            if (menuItem == null) {
                throw new OrderValidationException("'" + item.itemName() + "' isn't on this restaurant's menu");
            }
            if (!menuItem.available()) {
                throw new OrderValidationException(menuItem.name() + " is currently unavailable");
            }

            VariantSnapshot chosenVariant = resolveVariant(menuItem, item.variantId());
            BigDecimal baseUnitPrice = chosenVariant != null ? chosenVariant.price() : menuItem.basePrice();

            List<AddonSnapshot> chosenAddons = resolveAddons(menuItem, item.addonIds());
            BigDecimal addonsTotal = chosenAddons.stream()
                    .map(AddonSnapshot::priceDelta).reduce(BigDecimal.ZERO, BigDecimal::add);

            BigDecimal expectedUnitPrice = baseUnitPrice.add(addonsTotal);
            if (expectedUnitPrice.compareTo(item.unitPrice()) != 0) {
                throw new OrderValidationException("Price for " + menuItem.name() + " has changed - please refresh your cart");
            }

            BigDecimal lineTotal = item.unitPrice().multiply(BigDecimal.valueOf(item.quantity()));
            foodSubtotal = foodSubtotal.add(lineTotal);

            OrderItem row = OrderItem.builder()
                    .menuItemId(menuItem.id())
                    .itemName(menuItem.name())
                    .quantity(item.quantity())
                    .unitPrice(item.unitPrice())
                    .lineTotal(lineTotal)
                    .variantId(chosenVariant == null ? null : chosenVariant.id())
                    .variantName(chosenVariant == null ? null : chosenVariant.name())
                    .build();
            for (AddonSnapshot addon : chosenAddons) {
                row.addAddon(OrderItemAddon.builder()
                        .addonId(addon.id())
                        .name(addon.name())
                        .price(addon.priceDelta())
                        .build());
            }
            order.addItem(row);
        }

        BigDecimal distanceKm = haversineKm(restaurant.latitude(), restaurant.longitude(),
                zone.getLatitude(), zone.getLongitude());
        FeeBand band = pricingService.pickBand(distanceKm);
        BigDecimal deliveryFee  = naira(band.getFee());
        BigDecimal serviceFee   = pricingService.computeServiceFee(foodSubtotal);
        BigDecimal packagingFee = naira(restaurant.packagingFee() == null ? BigDecimal.ZERO : restaurant.packagingFee());
        BigDecimal total = naira(foodSubtotal
                .add(packagingFee)
                .add(deliveryFee)
                .add(serviceFee)
                .subtract(order.getDeliveryFeeDiscount()));

        order.setSubtotal(foodSubtotal);
        order.setDistanceKm(distanceKm);
        order.setDeliveryFee(deliveryFee);
        order.setServiceFee(serviceFee);
        order.setPackagingFee(packagingFee);
        order.setTotal(total);

        CustomerOrder saved = repository.save(order);
        recordHistory(saved, null, saved.getStatus(), customerId, ActorRole.CUSTOMER, null);
        publishStatusChanged(saved);
        return saved;
    }

    /**
     * Returns the chosen variant (or null when the item has none) and enforces the required /
     * forbidden / belongs-to-item rules with human-readable messages. "Choose a size for X" is
     * phrased that way to match the UI label; vendors use "size" for most variant groups today.
     */
    private static VariantSnapshot resolveVariant(MenuItemSnapshot menuItem, UUID variantId) {
        if (menuItem.hasVariants()) {
            if (variantId == null) {
                throw new OrderValidationException("Choose a size for " + menuItem.name());
            }
            VariantSnapshot variant = menuItem.findVariant(variantId).orElseThrow(() ->
                    new OrderValidationException("That size doesn't belong to " + menuItem.name()));
            if (!variant.available()) {
                throw new OrderValidationException(
                        variant.name() + " is currently unavailable for " + menuItem.name());
            }
            return variant;
        }
        if (variantId != null) {
            throw new OrderValidationException(menuItem.name() + " has no sizes");
        }
        return null;
    }

    /**
     * Validates the selected add-on ids against the live menu and returns the matching
     * snapshots in request order. Rules enforced here, each with its own 409 message:
     * unknown id for this item, unavailable add-on, a duplicate id, and per-group min/max
     * (min >= 1 is treated as "required"; vendor-service has no separate required column).
     * An empty selection is only allowed when every group has {@code minSelect == 0}.
     */
    private static List<AddonSnapshot> resolveAddons(MenuItemSnapshot menuItem, List<UUID> addonIds) {
        List<UUID> ids = addonIds == null ? List.of() : addonIds;
        Set<UUID> seen = new HashSet<>();
        Map<UUID, List<AddonSnapshot>> perGroup = new LinkedHashMap<>();
        List<AddonSnapshot> chosen = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            if (!seen.add(id)) {
                throw new OrderValidationException("You can't choose the same option twice for " + menuItem.name());
            }
            AddonGroupSnapshot group = menuItem.findAddonGroupFor(id).orElseThrow(() ->
                    new OrderValidationException("That option isn't offered on " + menuItem.name()));
            AddonSnapshot addon = group.findAddon(id).orElseThrow();
            if (!addon.available()) {
                throw new OrderValidationException(addon.name() + " is currently unavailable");
            }
            chosen.add(addon);
            perGroup.computeIfAbsent(group.id(), k -> new ArrayList<>()).add(addon);
        }
        for (AddonGroupSnapshot group : menuItem.groups()) {
            int count = perGroup.getOrDefault(group.id(), List.of()).size();
            if (count < group.minSelect()) {
                String verb = group.minSelect() == 1 ? "Pick 1 " : "Pick at least " + group.minSelect() + " ";
                throw new OrderValidationException(verb + group.name() + " for " + menuItem.name());
            }
            if (count > group.maxSelect()) {
                String limit = group.maxSelect() == 1 ? "At most 1 " : "At most " + group.maxSelect() + " ";
                throw new OrderValidationException(limit + group.name() + " for " + menuItem.name());
            }
        }
        return chosen;
    }

    /** Great-circle distance in kilometres, rounded to 3 decimal places (same scale as fee_bands). */
    private static BigDecimal haversineKm(BigDecimal lat1, BigDecimal lon1, BigDecimal lat2, BigDecimal lon2) {
        double meters = ZoneService.haversineM(lat1.doubleValue(), lon1.doubleValue(),
                lat2.doubleValue(), lon2.doubleValue());
        return BigDecimal.valueOf(meters / 1000.0).setScale(3, RoundingMode.HALF_UP);
    }

    /** Money amounts in orders are stored with scale 2 but rounded to whole naira (HALF_UP). */
    private static BigDecimal naira(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.HALF_UP).setScale(2, RoundingMode.UNNECESSARY);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse get(UUID customerId, UUID orderId) {
        return toResponse(loadForCustomer(customerId, orderId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> listCustomer(UUID customerId) {
        return repository.findByCustomerIdOrderByCreatedAtDesc(customerId).stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> listRestaurant(UUID restaurantId) {
        // Vendors never see AWAITING_PAYMENT: those orders may still be cancelled by the timeout
        // job if the customer never completes payment, and a vendor shouldn't act on an un-paid order.
        return repository.findByRestaurantIdAndStatusNotOrderByCreatedAtDesc(restaurantId, OrderStatus.AWAITING_PAYMENT)
                .stream().map(this::toResponse).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderStatusHistoryResponse> listRestaurantHistory(UUID restaurantId) {
        return historyRepository.findByRestaurantId(restaurantId).stream()
                .map(OrderStatusHistoryResponse::from)
                .toList();
    }

    @Override
    @Transactional
    public OrderResponse cancel(UUID customerId, UUID orderId, boolean confirmForfeit) {
        CustomerOrder order = loadForCustomer(customerId, orderId);
        OrderStatus from = order.getStatus();
        switch (from) {
            case AWAITING_PAYMENT -> {
                // Nothing was paid; just cancel.
            }
            case PLACED -> {
                // Customer cancels after paying but before the vendor accepts: full refund, platform
                // absorbs the Paystack fee.
                if (order.getPaymentStatus() == PaymentStatus.PAID) {
                    order.setPaymentStatus(PaymentStatus.REFUND_PENDING);
                    eventPublisher.publishEvent(new RefundRequestedEvent(
                            order.getId(), order.getTotal(),
                            RefundRequestedEvent.Reason.CUSTOMER_CANCELLED_PLACED.name(),
                            RefundRequestedEvent.FeeBearer.PLATFORM, clock.instant()));
                }
            }
            case ACCEPTED -> {
                // Vendor has already started arrangements. The money is forfeited to the vendor;
                // no refund. Customer must explicitly confirm so a mis-tap can't cost them.
                if (!confirmForfeit) {
                    throw new ForfeitConfirmationRequiredException(
                            "Cancelling now forfeits the payment to the vendor. Confirm to proceed.");
                }
                if (order.getPaymentStatus() == PaymentStatus.PAID) {
                    order.setPaymentStatus(PaymentStatus.FORFEITED);
                }
            }
            default -> throw new IllegalOrderTransitionException(
                    "Orders in " + from + " can no longer be cancelled by the customer");
        }
        return changeStatus(order, OrderStatus.CANCELLED, customerId, ActorRole.CUSTOMER, null);
    }

    @Override
    public OrderResponse updateStatus(Jwt jwt, UUID orderId, OrderStatus status, String reason) {
        if (status == OrderStatus.REJECTED && (reason == null || reason.isBlank())) {
            throw new OrderValidationException("A reason is required when rejecting an order");
        }
        List<String> roles = jwt.getClaimAsStringList("roles");
        boolean isVendor = roles != null && roles.contains("VENDOR");
        boolean isSuperadmin = roles != null && roles.contains("SUPERADMIN");
        ActorRole actorRole = isSuperadmin ? ActorRole.SUPERADMIN : ActorRole.VENDOR;
        UUID actorId = UUID.fromString(jwt.getSubject());

        if (isVendor && !isSuperadmin) {
            // Short read-only tx to grab restaurantId, then do the vendor HTTP call with NO
            // transaction open: a slow upstream would otherwise hold a DB connection.
            UUID restaurantId = self.readRestaurantId(orderId);
            String bearer = "Bearer " + jwt.getTokenValue();
            if (!vendorClient.isCallerStaffAt(bearer, restaurantId)) {
                throw new NotRestaurantStaffException("You're not staff at this order's restaurant");
            }
        }
        // Rider assignment is not available until Dispatch owns that relationship.
        return self.applyStatusTransition(orderId, status, actorId, actorRole, reason);
    }

    @Transactional(readOnly = true)
    public UUID readRestaurantId(UUID orderId) {
        return repository.findById(orderId).map(CustomerOrder::getRestaurantId)
                .orElseThrow(OrderNotFoundException::new);
    }

    @Transactional
    public OrderResponse applyStatusTransition(UUID orderId, OrderStatus status,
                                               UUID actorId, ActorRole actorRole, String reason) {
        CustomerOrder order = repository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        return applyTransition(order, status, actorId, actorRole, reason);
    }

    private OrderResponse applyTransition(CustomerOrder order, OrderStatus status,
                                          UUID actorId, ActorRole actorRole, String reason) {
        boolean allowed = switch (order.getStatus()) {
            // AWAITING_PAYMENT only moves via payment events or the timeout job, not this endpoint.
            case AWAITING_PAYMENT -> false;
            case PLACED -> status == OrderStatus.ACCEPTED || status == OrderStatus.REJECTED;
            case ACCEPTED -> status == OrderStatus.PREPARING;
            case PREPARING -> status == OrderStatus.READY_FOR_PICKUP;
            case READY_FOR_PICKUP -> status == OrderStatus.PICKED_UP;
            case PICKED_UP -> status == OrderStatus.DELIVERED;
            case DELIVERED, CANCELLED, REJECTED -> false;
        };
        if (!allowed) {
            throw new IllegalOrderTransitionException("Order cannot move from " + order.getStatus() + " to " + status);
        }
        // Rejecting a paid order means a full refund with the vendor absorbing the Paystack fee.
        // The vendor pays via deductions from future payouts (payment-service handles that).
        if (status == OrderStatus.REJECTED && order.getPaymentStatus() == PaymentStatus.PAID) {
            order.setPaymentStatus(PaymentStatus.REFUND_PENDING);
            eventPublisher.publishEvent(new RefundRequestedEvent(
                    order.getId(), order.getTotal(),
                    RefundRequestedEvent.Reason.VENDOR_REJECTED.name(),
                    RefundRequestedEvent.FeeBearer.VENDOR, clock.instant()));
        }
        return changeStatus(order, status, actorId, actorRole, reason);
    }

    /**
     * Idempotent: duplicate payment-succeeded events do nothing. Only flips the order to PLACED
     * when it is still AWAITING_PAYMENT. If the order was already cancelled by the timeout job,
     * the caller (payment listener) sees the no-op flag and issues a late-payment refund.
     */
    @Transactional
    public boolean markPaid(UUID orderId) {
        CustomerOrder order = repository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) return false;
        order.setPaymentStatus(PaymentStatus.PAID);
        changeStatus(order, OrderStatus.PLACED, null, ActorRole.SYSTEM, "payment-succeeded");
        return true;
    }

    /**
     * Records a failed attempt. The order stays AWAITING_PAYMENT so the customer can retry
     * until PaymentTimeoutScheduler cancels it at the 20-minute mark; a later successful
     * attempt is still accepted by {@link #markPaid}. Idempotent: only AWAITING_PAYMENT is
     * affected.
     */
    @Transactional
    public void markPaymentFailed(UUID orderId) {
        CustomerOrder order = repository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) return;
        order.setPaymentStatus(PaymentStatus.FAILED);
    }

    /** Idempotent: REFUND_PENDING or PAID move to REFUNDED; anything else is a no-op. */
    @Transactional
    public void markRefunded(UUID orderId) {
        CustomerOrder order = repository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        PaymentStatus p = order.getPaymentStatus();
        if (p != PaymentStatus.REFUND_PENDING && p != PaymentStatus.PAID) return;
        order.setPaymentStatus(PaymentStatus.REFUNDED);
        // No status transition on a refund-completed - the order was already in its terminal state.
    }

    /**
     * Requests a late-payment refund: payment arrived after the timeout job cancelled the
     * order, OR after an earlier attempt was marked payment_status=FAILED and never retried.
     * Meal Move pays the Paystack fee (per docs/payment-service-plan.md).
     *
     * <p>The old guard required {@code payment_status=UNPAID}, which is wrong once
     * payment-service's webhook has set FAILED: the money has still been taken, the
     * customer still needs a refund.
     */
    @Transactional
    public void requestLatePaymentRefund(UUID orderId, BigDecimal amount) {
        CustomerOrder order = repository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        PaymentStatus p = order.getPaymentStatus();
        if (p != PaymentStatus.UNPAID && p != PaymentStatus.FAILED) return;
        order.setPaymentStatus(PaymentStatus.REFUND_PENDING);
        eventPublisher.publishEvent(new RefundRequestedEvent(
                order.getId(), amount, RefundRequestedEvent.Reason.LATE_PAYMENT.name(),
                RefundRequestedEvent.FeeBearer.PLATFORM, clock.instant()));
    }

    /** Cancels an AWAITING_PAYMENT order that has run past its payment window. */
    @Transactional
    public void cancelExpired(UUID orderId) {
        CustomerOrder order = repository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) return;
        changeStatus(order, OrderStatus.CANCELLED, null, ActorRole.SYSTEM, "payment-timeout");
    }

    private OrderResponse changeStatus(CustomerOrder order, OrderStatus status,
                                       UUID actorId, ActorRole actorRole, String reason) {
        OrderStatus from = order.getStatus();
        order.setStatus(status);
        recordHistory(order, from, status, actorId, actorRole, reason);
        publishStatusChanged(order);
        return toResponse(order);
    }

    private void recordHistory(CustomerOrder order, OrderStatus from, OrderStatus to,
                               UUID actorId, ActorRole actorRole, String reason) {
        historyRepository.save(OrderStatusHistory.builder()
                .orderId(order.getId())
                .fromStatus(from)
                .toStatus(to)
                .changedBy(actorId)
                .changedByRole(actorRole)
                .reason(reason)
                .build());
    }

    private void publishStatusChanged(CustomerOrder order) {
        eventPublisher.publishEvent(new OrderStatusChangedEvent(order.getId(), order.getCustomerId(),
                order.getRestaurantId(), order.getStatus(), order.getPaymentStatus(), clock.instant()));
    }

    private OrderResponse toResponse(CustomerOrder order) {
        return OrderResponse.from(order, paymentProperties.timeout());
    }

    private CustomerOrder loadForCustomer(UUID customerId, UUID orderId) {
        return repository.findByIdAndCustomerId(orderId, customerId)
                .orElseThrow(OrderNotFoundException::new);
    }
}
