package org.example.repository;

import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.entity.Order;
import org.example.entity.OrderItem;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;

public interface OrderRepository extends JpaRepository<Order, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    java.util.Optional<Order> findByIdForUpdate(Long id);

    // Null owner or type disables that filter.
    String FILTER = """
            from Order o
            where (:userId is null or o.userId = :userId)
              and (:type is null or o.orderType = :type)
              and o.status in :statuses
            """;

    @Query("select o " + FILTER + " order by o.createdAt desc, o.id desc")
    List<Order> search(Long userId, Collection<OrderStatus> statuses, OrderType type, Pageable pageable);

    @Query("select count(o) " + FILTER)
    long countMatching(Long userId, Collection<OrderStatus> statuses, OrderType type);

    @Query("select i from OrderItem i where i.order.id in :orderIds order by i.id")
    List<OrderItem> findItemsForOrders(Collection<Long> orderIds);

    default List<Order> findPage(Long userId, Collection<OrderStatus> statuses, OrderType type, int page, int size) {
        return search(userId, statuses, type, PageRequest.of(page, size));
    }
}
