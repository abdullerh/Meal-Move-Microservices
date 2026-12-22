package com.mealmove.order.service.impl;

import com.mealmove.order.client.MenuItemSnapshot;
import com.mealmove.order.client.RestaurantSnapshot;
import com.mealmove.order.client.VendorManagementClient;
import com.mealmove.order.dto.request.CreateOrderRequest;
import com.mealmove.order.dto.response.OrderResponse;
import com.mealmove.order.enums.OrderStatus;
import com.mealmove.order.event.OrderEventPublisher;
import com.mealmove.order.model.CustomerOrder;
import com.mealmove.order.model.OrderItem;
import com.mealmove.order.repository.OrderRepository;
import com.mealmove.order.service.OrderNotFoundException;
import com.mealmove.order.service.OrderService;
import com.mealmove.order.service.OrderValidationException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service @RequiredArgsConstructor
public class OrderServiceImpl implements OrderService {
    private final OrderRepository repository;
    private final OrderEventPublisher eventPublisher;
    private final VendorManagementClient vendorClient;

    @Transactional
    public OrderResponse create(UUID customerId, CreateOrderRequest request) {
        RestaurantSnapshot restaurant = vendorClient.fetchRestaurant(request.restaurantId());
        if (!restaurant.open()) {
            throw new OrderValidationException("This restaurant isn't accepting orders right now");
        }

        Map<UUID, MenuItemSnapshot> menu = vendorClient.fetchMenuItems(request.restaurantId()).stream()
                .collect(Collectors.toMap(MenuItemSnapshot::id, m -> m));

        for (CreateOrderRequest.Item item : request.items()) {
            MenuItemSnapshot menuItem = menu.get(item.menuItemId());
            if (menuItem == null) {
                throw new OrderValidationException("'" + item.itemName() + "' isn't on this restaurant's menu");
            }
            if (!menuItem.available()) {
                throw new OrderValidationException(menuItem.name() + " is currently unavailable");
            }
            // Items with variants price per-variant - we can't validate unitPrice against basePrice for those yet.
            if (!menuItem.hasVariants() && menuItem.basePrice().compareTo(item.unitPrice()) != 0) {
                throw new OrderValidationException("Price for " + menuItem.name() + " has changed - please refresh your cart");
            }
        }

        BigDecimal subtotal = request.items().stream()
                .map(i -> i.unitPrice().multiply(BigDecimal.valueOf(i.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal fee = BigDecimal.ZERO;
        CustomerOrder order = CustomerOrder.builder().customerId(customerId).restaurantId(request.restaurantId())
                .deliveryAddress(request.deliveryAddress()).customerNote(request.customerNote())
                .status(OrderStatus.PLACED).subtotal(subtotal).deliveryFee(fee).total(subtotal.add(fee)).build();
        request.items().forEach(i -> order.addItem(OrderItem.builder().menuItemId(i.menuItemId())
                .itemName(i.itemName()).quantity(i.quantity()).unitPrice(i.unitPrice())
                .lineTotal(i.unitPrice().multiply(BigDecimal.valueOf(i.quantity()))).build()));
        CustomerOrder saved = repository.save(order);
        eventPublisher.publishStatusChanged(saved);
        return OrderResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public OrderResponse get(UUID customerId, UUID id) { return OrderResponse.from(loadForCustomer(customerId, id)); }

    @Transactional(readOnly = true)
    public List<OrderResponse> listCustomer(UUID customerId) {
        return repository.findByCustomerIdOrderByCreatedAtDesc(customerId).stream().map(OrderResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> listRestaurant(UUID restaurantId) {
        return repository.findByRestaurantIdOrderByCreatedAtDesc(restaurantId).stream().map(OrderResponse::from).toList();
    }

    @Transactional
    public OrderResponse cancel(UUID customerId, UUID id) {
        CustomerOrder order = loadForCustomer(customerId, id);
        if (order.getStatus() != OrderStatus.PLACED && order.getStatus() != OrderStatus.ACCEPTED)
            throw new IllegalStateException("Only placed or accepted orders can be cancelled");
        return changeStatus(order, OrderStatus.CANCELLED);
    }

    @Transactional
    public OrderResponse updateStatus(Jwt jwt, UUID id, OrderStatus status) {
        CustomerOrder order = repository.findById(id).orElseThrow(OrderNotFoundException::new);

        List<String> roles = jwt.getClaimAsStringList("roles");
        boolean isVendor = roles != null && roles.contains("VENDOR");
        boolean isSuperadmin = roles != null && roles.contains("SUPERADMIN");

        if (isVendor && !isSuperadmin) {
            String bearer = "Bearer " + jwt.getTokenValue();
            if (!vendorClient.isCallerStaffAt(bearer, order.getRestaurantId())) {
                throw new OrderValidationException("You're not staff at this order's restaurant");
            }
        }
        // RIDER has no per-order ownership check yet - that needs Dispatch Service's
        // rider-assignment data, which doesn't exist yet.

        boolean allowed = switch (order.getStatus()) {
            case PLACED -> status == OrderStatus.ACCEPTED || status == OrderStatus.REJECTED;
            case ACCEPTED -> status == OrderStatus.PREPARING || status == OrderStatus.CANCELLED;
            case PREPARING -> status == OrderStatus.READY_FOR_PICKUP;
            case READY_FOR_PICKUP -> status == OrderStatus.PICKED_UP;
            case PICKED_UP -> status == OrderStatus.DELIVERED;
            default -> false;
        };
        if (!allowed) throw new IllegalStateException("Order cannot move from " + order.getStatus() + " to " + status);
        return changeStatus(order, status);
    }

    private OrderResponse changeStatus(CustomerOrder order, OrderStatus status) {
        order.setStatus(status);
        OrderResponse response = OrderResponse.from(order);
        eventPublisher.publishStatusChanged(order);
        return response;
    }

    private CustomerOrder loadForCustomer(UUID customerId, UUID id) {
        return repository.findByIdAndCustomerId(id, customerId).orElseThrow(OrderNotFoundException::new);
    }
}
