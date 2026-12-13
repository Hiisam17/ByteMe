package org.example.dto;

import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.entity.Order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record OrderDto(Long id, Long userId, OrderType orderType, OrderStatus status,
        String tableNumber, String recipientName, String shippingPhone, String shippingAddress,
        PaymentMethod paymentMethod, String note, Long confirmedBy, Instant confirmedAt,
        Instant cancelledAt, Instant completedAt, Instant createdAt, Instant updatedAt,
        List<OrderItemDto> items, BigDecimal totalAmount) {

    public static OrderDto fromEntity(Order order) {
        return fromEntity(order, order.getItems().stream().map(OrderItemDto::fromEntity).toList());
    }

    public static OrderDto fromEntity(Order order, List<OrderItemDto> items) {
        // Sum item totals using snapshot prices.
        BigDecimal total = items.stream().map(OrderItemDto::lineTotal).reduce(new BigDecimal("0.00"), BigDecimal::add);
        return new OrderDto(order.getId(), order.getUserId(), order.getOrderType(), order.getStatus(),
                order.getTableNumber(), order.getRecipientName(), order.getShippingPhone(), order.getShippingAddress(),
                order.getPaymentMethod(), order.getNote(), order.getConfirmedBy(), order.getConfirmedAt(),
                order.getCancelledAt(), order.getCompletedAt(), order.getCreatedAt(), order.getUpdatedAt(),
                items, total);
    }
}
