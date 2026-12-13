package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.dto.OrderItemDto;
import org.example.dto.OrderPage;
import org.example.entity.*;
import org.example.repository.OrderRepository;
import org.example.shared.api.Role;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class OrderService {
    // Default queue excludes finished orders.
    private static final List<OrderStatus> EMPLOYEE_QUEUE =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PROCESSING, OrderStatus.SHIPPING);

    private final OrderRepository orders;
    private final CartService cartService;
    private final FoodService foodService;
    private final Clock clock;

    // Checkout runs atomically.
    @Transactional
    public OrderDto create(long customerId, CreateOrderRequest request) {
        CreateOrderRequest input = applyOrderTypeRules(request);
        Cart cart = cartService.getCartForCheckout(customerId).orElse(null);
        Map<Long, Integer> items = new LinkedHashMap<>();
        if (cart != null) {
            cart.getItems().forEach(item -> items.put(item.getFoodId(), item.getQuantity()));
        }
        if (items.isEmpty()) throw BusinessException.invalid("EMPTY_CART", "Giỏ hàng đang rỗng.");

        Instant now = now();
        Order order = Order.builder()
                .userId(customerId)
                .orderType(input.orderType())
                .status(OrderStatus.PENDING)
                .tableNumber(input.tableNumber())
                .recipientName(input.recipientName())
                .shippingPhone(input.shippingPhone())
                .shippingAddress(input.shippingAddress())
                .paymentMethod(input.paymentMethod())
                .note(input.note())
                .createdAt(now)
                .updatedAt(now)
                .build();
        // Reserve stock and snapshot each item.
        foodService.lockStockRows(items.keySet());
        items.forEach((foodId, quantity) -> {
            FoodDto food = foodService.reserveStock(foodId, quantity);
            order.getItems().add(OrderItem.builder()
                    .order(order)
                    .foodId(foodId)
                    .foodName(food.name())
                    .unitPrice(food.price())
                    .quantity(quantity)
                    .build());
        });
        Order saved = orders.save(order);
        // Clear the cart after saving.
        cartService.clearCheckedOutCart(cart);
        return OrderDto.fromEntity(saved);
    }

    @Transactional(readOnly = true)
    public OrderPage list(long userId, Role role, OrderStatus status, OrderType type, int page, int size) {
        // Check page bounds and prevent offset overflow.
        if (page < 0 || size < 1 || size > 100 || page > Integer.MAX_VALUE / size) {
            throw BusinessException.invalid("VALIDATION_ERROR", "page >= 0; size từ 1 đến 100.");
        }
        List<OrderStatus> statuses;
        if (status != null) statuses = List.of(status);
        else if (role == Role.EMPLOYEE) statuses = EMPLOYEE_QUEUE;
        else statuses = List.of(OrderStatus.values());
        // Customers only see their own orders.
        Long ownerId = role == Role.CUSTOMER ? userId : null;

        List<Order> pageOrders = orders.findPage(ownerId, statuses, type, page, size);
        List<OrderDto> content = List.of();
        if (!pageOrders.isEmpty()) {
            List<Long> orderIds = pageOrders.stream().map(Order::getId).toList();
            Map<Long, List<OrderItemDto>> itemsByOrder = orders.findItemsForOrders(orderIds).stream()
                    .collect(Collectors.groupingBy(item -> item.getOrder().getId(),
                            Collectors.mapping(OrderItemDto::fromEntity, Collectors.toUnmodifiableList())));
            content = pageOrders.stream()
                    .map(order -> OrderDto.fromEntity(order, itemsByOrder.getOrDefault(order.getId(), List.of())))
                    .toList();
        }
        return new OrderPage(content, page, size, orders.countMatching(ownerId, statuses, type));
    }

    @Transactional(readOnly = true)
    public OrderDto get(long userId, Role role, long orderId) {
        Order order = orders.findById(orderId).orElseThrow(OrderService::orderNotFound);
        if (role == Role.CUSTOMER) requireOwner(order, userId);
        return OrderDto.fromEntity(order);
    }

    @Transactional
    public OrderDto cancel(long customerId, long orderId) {
        Order order = orders.findByIdForUpdate(orderId).orElseThrow(OrderService::orderNotFound);
        requireOwner(order, customerId);
        if (!OrderTransitionPolicy.allows(Role.CUSTOMER, order.getOrderType(), order.getStatus(), OrderStatus.CANCELLED)) {
            throw invalidTransition();
        }
        return OrderDto.fromEntity(moveTo(order, OrderStatus.CANCELLED, customerId));
    }

    @Transactional
    public OrderDto confirm(long employeeId, long orderId) {
        return updateStatus(employeeId, orderId, OrderStatus.CONFIRMED);
    }

    @Transactional
    public OrderDto updateStatus(long employeeId, long orderId, OrderStatus next) {
        if (next == OrderStatus.PENDING) {
            throw BusinessException.invalid("VALIDATION_ERROR", "Không thể chuyển đơn về PENDING.");
        }
        Order order = orders.findByIdForUpdate(orderId).orElseThrow(OrderService::orderNotFound);
        if (!OrderTransitionPolicy.allows(Role.EMPLOYEE, order.getOrderType(), order.getStatus(), next)) {
            throw invalidTransition();
        }
        return OrderDto.fromEntity(moveTo(order, next, employeeId));
    }

    private Order moveTo(Order order, OrderStatus next, long actorId) {
        Instant now = now();
        if (next == OrderStatus.CANCELLED) {
            // Restore reserved stock.
            foodService.lockStockRows(order.getItems().stream().map(OrderItem::getFoodId).toList());
            order.getItems().forEach(item -> foodService.releaseStock(item.getFoodId(), item.getQuantity()));
            order.setCancelledAt(now);
        }
        if (next == OrderStatus.CONFIRMED) {
            // Record who confirmed and when.
            order.setConfirmedBy(actorId);
            order.setConfirmedAt(now);
        }
        if (next == OrderStatus.COMPLETED) order.setCompletedAt(now);
        // JPA persists changes at commit.
        order.setStatus(next);
        order.setUpdatedAt(now);
        return order;
    }

    // Validate fields for each order type.
    private static CreateOrderRequest applyOrderTypeRules(CreateOrderRequest input) {
        String note = trimToNull(input.note());
        if (input.orderType() == OrderType.DINE_IN) {
            if (input.recipientName() != null || input.shippingPhone() != null || input.shippingAddress() != null
                    || input.paymentMethod() == PaymentMethod.COD)
                throw BusinessException.invalid("VALIDATION_ERROR", "DINE_IN không nhận thông tin giao hàng hoặc thanh toán COD.");
            return new CreateOrderRequest(input.orderType(), required(input.tableNumber(), "tableNumber"),
                    null, null, null, input.paymentMethod(), note);
        }
        if (input.tableNumber() != null || input.paymentMethod() == PaymentMethod.CASH)
            throw BusinessException.invalid("VALIDATION_ERROR", "DELIVERY không nhận tableNumber hoặc thanh toán CASH.");
        return new CreateOrderRequest(input.orderType(), null, required(input.recipientName(), "recipientName"),
                required(input.shippingPhone(), "shippingPhone"),
                required(input.shippingAddress(), "shippingAddress"), input.paymentMethod(), note);
    }

    private static String required(String value, String field) {
        String result = trimToNull(value);
        if (result == null) throw BusinessException.invalid("VALIDATION_ERROR", field + " là bắt buộc với loại đơn này.");
        return result;
    }

    // Treat blank text as missing.
    private static String trimToNull(String value) {
        String result = value == null ? null : value.trim();
        return result == null || result.isEmpty() ? null : result;
    }

    private static void requireOwner(Order order, long customerId) {
        if (!order.getUserId().equals(customerId))
            throw BusinessException.forbidden("FORBIDDEN", "Đơn hàng không thuộc khách hàng hiện tại.");
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static BusinessException orderNotFound() {
        return BusinessException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    private static BusinessException invalidTransition() {
        return BusinessException.conflict("INVALID_ORDER_TRANSITION", "Không thể chuyển trạng thái đơn hàng.");
    }
}
