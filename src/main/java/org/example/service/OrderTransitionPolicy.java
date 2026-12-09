package org.example.service;

import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.shared.api.Role;

/** Pure transition table. Side effects and error mapping stay in OrderService. */
public final class OrderTransitionPolicy {
    private OrderTransitionPolicy() {
    }

    public static boolean allows(Role role, OrderType type, OrderStatus current, OrderStatus next) {
        if (role == null || type == null || current == null || next == null || next == OrderStatus.PENDING) {
            return false;
        }
        if (role == Role.CUSTOMER) {
            return current == OrderStatus.PENDING && next == OrderStatus.CANCELLED;
        }
        if (role != Role.EMPLOYEE) {
            return false;
        }
        return switch (current) {
            case PENDING -> next == OrderStatus.CONFIRMED || next == OrderStatus.CANCELLED;
            case CONFIRMED -> next == OrderStatus.PROCESSING || next == OrderStatus.CANCELLED;
            case PROCESSING -> next == OrderStatus.CANCELLED
                    || (type == OrderType.DINE_IN && next == OrderStatus.COMPLETED)
                    || (type == OrderType.DELIVERY && next == OrderStatus.SHIPPING);
            case SHIPPING -> next == OrderStatus.COMPLETED
                    || (type == OrderType.DELIVERY && next == OrderStatus.CANCELLED);
            case COMPLETED, CANCELLED -> false;
        };
    }
}
