package org.example;

import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.service.OrderTransitionPolicy;
import org.example.shared.api.Role;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OrderTransitionPolicyTest {
    @Test
    void policyCoversEveryRoleTypeSourceAndDestination() {
        for (Role role : Role.values()) {
            for (OrderType type : OrderType.values()) {
                for (OrderStatus current : OrderStatus.values()) {
                    for (OrderStatus next : OrderStatus.values()) {
                        boolean expected = role == Role.CUSTOMER
                                ? current == OrderStatus.PENDING && next == OrderStatus.CANCELLED
                                : role == Role.EMPLOYEE && employeeAllows(type, current, next);
                        assertEquals(expected, OrderTransitionPolicy.allows(role, type, current, next),
                                () -> role + " " + type + " " + current + " -> " + next);
                    }
                }
            }
        }
    }

    @Test
    void employeeCanCancelDeliveryWhileShippingForM1() {
        assertEquals(true, OrderTransitionPolicy.allows(
                Role.EMPLOYEE, OrderType.DELIVERY, OrderStatus.SHIPPING, OrderStatus.CANCELLED));
        assertEquals(false, OrderTransitionPolicy.allows(
                Role.CUSTOMER, OrderType.DELIVERY, OrderStatus.SHIPPING, OrderStatus.CANCELLED));
        assertEquals(false, OrderTransitionPolicy.allows(
                Role.EMPLOYEE, OrderType.DINE_IN, OrderStatus.SHIPPING, OrderStatus.CANCELLED));
    }

    private static boolean employeeAllows(OrderType type, OrderStatus current, OrderStatus next) {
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
