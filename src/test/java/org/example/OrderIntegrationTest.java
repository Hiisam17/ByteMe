package org.example;

import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.hibernate.SessionFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.example.dto.AddToCartRequest;
import org.example.dto.FoodRequest;
import org.example.dto.UpdateCartItemRequest;
import org.example.service.CartService;
import org.example.service.FoodService;
import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.entity.*;
import org.example.service.OrderService;
import org.example.shared.api.Role;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.example.OrderServiceTest.CUSTOMER;
import static org.example.OrderServiceTest.EMPLOYEE;
import static org.example.OrderServiceTest.assertCode;
import static org.example.OrderServiceTest.dineIn;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class OrderIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("order_integration").withInitScript("db/schema.sql");

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
        TestAuthKeys.register(properties);
    }

    @Autowired JdbcTemplate db;
    @Autowired OrderService service;
    @Autowired FoodService menu;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired TransactionTemplate transactions;
    @MockitoSpyBean CartService carts;

    @BeforeEach void seed() {
        for (String table : List.of("order_items", "orders", "cart_items", "carts", "foods", "categories", "users"))
            db.update("DELETE FROM " + table);
        new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql"))
                .execute(Objects.requireNonNull(db.getDataSource()));
    }

    private CartService cartTarget() {
        return AopTestUtils.getUltimateTargetObject(carts);
    }

    @Test void cachedMenuReadsLiveStockAndReflectsCommittedMenuChanges() {
        var before = menu.getActiveFoods(null).stream().filter(food -> food.id() == 1L).findFirst().orElseThrow();
        assertEquals(before, menu.getActiveFoods(null).stream().filter(food -> food.id() == 1L).findFirst().orElseThrow());

        service.create(CUSTOMER, dineIn());
        var afterOrder = menu.getActiveFoods(null).stream().filter(food -> food.id() == 1L).findFirst().orElseThrow();
        assertEquals(stock(1), afterOrder.stockQuantity());
        assertTrue(afterOrder.stockQuantity() < before.stockQuantity());

        menu.updateFood(1L, new FoodRequest(before.categoryId(), "Byteme test menu name", before.description(),
                before.price(), before.imageUrl(), null, null));
        assertEquals("Byteme test menu name", menu.getActiveFoods(null).stream()
                .filter(food -> food.id() == 1L).findFirst().orElseThrow().name());
        assertEquals(List.of(1L), menu.searchFoods("Byteme test menu name", null).stream().map(food -> food.id()).toList());

        menu.deleteFood(1L);
        assertTrue(menu.searchFoods("Byteme test menu name", null).isEmpty());
    }

    @Test void checkoutPersistsSnapshotsUpdatesStockAndClearsCart() {
        int originalStock = stock(1);
        AtomicReference<Cart> cartReadUnderOwnerLock = new AtomicReference<>();
        doAnswer(call -> {
            @SuppressWarnings("unchecked")
            var lockedCart = (java.util.Optional<Cart>) call.callRealMethod();
            Cart cart = lockedCart.orElseThrow();
            cartReadUnderOwnerLock.set(cart);
            return lockedCart;
        }).when(cartTarget()).getCartForCheckout(CUSTOMER);
        doAnswer(call -> {
            assertSame(cartReadUnderOwnerLock.get(), call.getArgument(0),
                    "Checkout must clear the cart instance it read under the User lock");
            call.callRealMethod();
            return null;
        }).when(cartTarget()).clearCheckedOutCart(any(Cart.class));
        var order = service.create(CUSTOMER, dineIn());
        assertEquals(OrderStatus.PENDING, order.status());
        assertEquals("B05", order.tableNumber());
        assertEquals("Ít cay", order.note());
        assertEquals(List.of(1L, 2L, 14L), order.items().stream().map(item -> item.foodId()).toList());
        int quantity = order.items().stream().filter(item -> item.foodId() == 1).findFirst().orElseThrow().quantity();
        assertEquals(originalStock - quantity, stock(1));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM carts WHERE id = 1", Integer.class));
        assertEquals(0, order.totalAmount().compareTo(total(order.id())));
        assertEquals("DINE_IN", db.queryForObject("SELECT order_type FROM orders WHERE id = ?", String.class, order.id()));
        db.update("UPDATE foods SET name = 'Tên mới sau checkout', price = price + 1000 WHERE id = 1");
        var read = service.get(CUSTOMER, Role.CUSTOMER, order.id());
        assertEquals(order.items(), read.items());
        assertEquals(order.totalAmount(), read.totalAmount());
        assertEquals(order.createdAt(), read.createdAt());
    }

    @Test void timestampsAreStoredAsUtcWallClock() {
        assertEquals("+00:00", db.queryForObject("SELECT @@session.time_zone", String.class));
        var order = service.create(CUSTOMER, dineIn());
        var stored = db.queryForObject("SELECT created_at FROM orders WHERE id = ?", LocalDateTime.class, order.id());
        assertEquals(order.createdAt(), stored.toInstant(ZoneOffset.UTC));
        assertTrue(Duration.between(stored.toInstant(ZoneOffset.UTC), Instant.now()).abs().toMinutes() < 2,
                "created_at phải là giờ UTC hiện tại, không lệch theo múi giờ JVM");
        var confirmed = service.confirm(EMPLOYEE, order.id());
        var confirmedAt = db.queryForObject("SELECT confirmed_at FROM orders WHERE id = ?", LocalDateTime.class, order.id());
        assertEquals(confirmed.confirmedAt(), confirmedAt.toInstant(ZoneOffset.UTC));
    }

    @Test void cartClearFailureRollsBackHeaderItemsStockAndCart() {
        int originalStock = stock(1);
        int originalCartItems = db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class);
        doAnswer(call -> {
            call.callRealMethod();
            throw new IllegalStateException("Synthetic cart failure");
        }).when(cartTarget()).clearCheckedOutCart(any(Cart.class));
        assertThrows(IllegalStateException.class, () -> service.create(CUSTOMER, dineIn()));
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
        assertEquals(16, db.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class));
        assertEquals(originalStock, stock(1));
        assertEquals(originalCartItems, db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class));
    }

    @Test void unavailableOrMissingFoodRollsBackEarlierReservations() {
        int stock1 = stock(1);
        db.update("UPDATE foods SET status = 'INACTIVE' WHERE id = 14");
        assertCode("FOOD_UNAVAILABLE", () -> service.create(CUSTOMER, dineIn()));
        assertEquals(stock1, stock(1));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class));
        db.update("UPDATE foods SET status = 'ACTIVE', stock_quantity = 1 WHERE id = 14");
        assertCode("INSUFFICIENT_STOCK", () -> service.create(CUSTOMER, dineIn()));
        assertEquals(stock1, stock(1));
        assertEquals(1, stock(14));
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    @Test void customerScopeEmployeeFiltersAndBothServingFlowsUseRealMysql() {
        var own = service.list(CUSTOMER, Role.CUSTOMER, null, null, 0, 20);
        assertTrue(own.content().stream().allMatch(order -> order.userId() == 4));
        assertEquals(db.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = 4", Long.class), own.totalElements());
        assertEquals(own.totalElements(), own.content().size());
        var newestFirst = own.content().stream().map(order -> order.createdAt()).toList();
        assertEquals(newestFirst.stream().sorted(java.util.Comparator.reverseOrder()).toList(), newestFirst);
        var active = service.list(EMPLOYEE, Role.EMPLOYEE, null, null, 0, 20);
        assertEquals(5, active.totalElements());
        assertTrue(active.content().stream().noneMatch(order ->
                order.status() == OrderStatus.COMPLETED || order.status() == OrderStatus.CANCELLED));
        assertTrue(service.list(EMPLOYEE, Role.EMPLOYEE, OrderStatus.SHIPPING, OrderType.DINE_IN, 0, 20).content().isEmpty());
        assertTrue(service.list(EMPLOYEE, Role.EMPLOYEE, null, OrderType.DELIVERY, 0, 20).content().stream()
                .allMatch(order -> order.orderType() == OrderType.DELIVERY));
        var page = service.list(CUSTOMER, Role.CUSTOMER, null, null, 0, 1);
        assertEquals(1, page.content().size());
        assertEquals(own.totalElements(), page.totalElements());
        var second = service.list(CUSTOMER, Role.CUSTOMER, null, null, 1, 1);
        assertEquals(own.content().get(1).id(), second.content().getFirst().id());
        assertTrue(service.list(CUSTOMER, Role.CUSTOMER, null, null, 1000, 20).content().isEmpty());
        assertEquals(OrderStatus.PROCESSING, service.updateStatus(EMPLOYEE, 1002, OrderStatus.PROCESSING).status());
        assertCode("INVALID_ORDER_TRANSITION", () -> service.updateStatus(EMPLOYEE, 1002, OrderStatus.SHIPPING));
        assertEquals(OrderStatus.COMPLETED, service.updateStatus(EMPLOYEE, 1002, OrderStatus.COMPLETED).status());
        var confirmed = service.confirm(EMPLOYEE, 1008);
        assertEquals(2L, confirmed.confirmedBy());
        assertNotNull(confirmed.confirmedAt());
        service.updateStatus(EMPLOYEE, 1008, OrderStatus.PROCESSING);
        service.updateStatus(EMPLOYEE, 1008, OrderStatus.SHIPPING);
        assertNotNull(service.updateStatus(EMPLOYEE, 1008, OrderStatus.COMPLETED).completedAt());
        assertEquals("COMPLETED", db.queryForObject("SELECT status FROM orders WHERE id = 1008", String.class));
        assertEquals(2L, db.queryForObject("SELECT confirmed_by FROM orders WHERE id = 1008", Long.class));
    }

    @Test void listingOrdersBatchesItemQueriesAndPreservesSnapshots() {
        // Make line ID order differ from food ID order and change the current menu price.
        db.update("UPDATE order_items SET id = 17 WHERE id = 15");
        db.update("UPDATE foods SET price = price + 1000 WHERE id = 9");
        var expected = List.of(1008L, 1001L, 1002L, 1003L, 1004L).stream()
                .map(id -> service.get(EMPLOYEE, Role.EMPLOYEE, id))
                .toList();

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean statisticsWereEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long statementsBefore = statistics.getPrepareStatementCount();
            var page = service.list(EMPLOYEE, Role.EMPLOYEE, null, null, 0, 20);
            long pageStatements = statistics.getPrepareStatementCount() - statementsBefore;
            assertTrue(pageStatements <= 3, () -> "Expected at most 3 statements, got " + pageStatements);
            assertEquals(expected, page.content());
            assertEquals(5, page.totalElements());

            statementsBefore = statistics.getPrepareStatementCount();
            var emptyPage = service.list(EMPLOYEE, Role.EMPLOYEE, null, null, 1, 20);
            long emptyPageStatements = statistics.getPrepareStatementCount() - statementsBefore;
            assertTrue(emptyPageStatements <= 2, () -> "Expected at most 2 statements, got " + emptyPageStatements);
            assertTrue(emptyPage.content().isEmpty());
            assertEquals(page.totalElements(), emptyPage.totalElements());
        } finally {
            statistics.setStatisticsEnabled(statisticsWereEnabled);
        }
    }

    @Test void employeeCancellationKeepsConfirmationAndRollsBackIfSavingFails() {
        int originalStock = stock(13);
        var cancelled = service.updateStatus(EMPLOYEE, 1003, OrderStatus.CANCELLED);
        assertEquals(OrderStatus.CANCELLED, cancelled.status());
        assertNotNull(cancelled.confirmedBy());
        assertNotNull(cancelled.confirmedAt());
        assertNotNull(cancelled.cancelledAt());
        assertEquals(originalStock + 2, stock(13));
        int before = stock(1);
        assertThrows(RuntimeException.class, () -> transactions.executeWithoutResult(status -> {
            service.cancel(CUSTOMER, 1001);
            throw new IllegalStateException("Synthetic failure after save");
        }));
        assertEquals(before, stock(1));
        assertEquals(OrderStatus.PENDING, service.get(CUSTOMER, Role.CUSTOMER, 1001).status());
    }

    @Test void cancellationRestoresStockOfFoodThatStoppedSelling() {
        int originalStock = stock(1);
        db.update("UPDATE foods SET status = 'INACTIVE' WHERE id = 1");
        service.cancel(CUSTOMER, 1001);
        assertEquals(originalStock + 2, stock(1));
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM orders WHERE id = 1001", String.class));
    }

    @Test void missingOrEmptyCartsDoNotCreateOrders() {
        db.update("DELETE FROM carts WHERE user_id = 6");
        assertCode("EMPTY_CART", () -> service.create(6, dineIn()));
        assertEquals(0, cartRows(6));
        db.update("DELETE FROM cart_items WHERE cart_id = 1");
        assertCode("EMPTY_CART", () -> service.create(CUSTOMER, dineIn()));
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    @Test void userWithoutCartSeesEmptyCartAndReadsDoNotInsertRows() {
        db.update("DELETE FROM carts WHERE user_id = 6");
        var cart = carts.getCart(6L);
        assertNull(cart.id());
        assertEquals(6L, cart.userId());
        assertTrue(cart.items().isEmpty());
        assertEquals(0, cartRows(6));
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.updateCartItem(6L, 1L, new UpdateCartItemRequest(2))).code());
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.removeCartItem(6L, 1L)).code());
        assertEquals(0, cartRows(6));
        assertEquals(2, db.queryForObject("SELECT quantity FROM cart_items WHERE id = 1", Integer.class));
        carts.addToCart(6L, add(5, 1));
        assertEquals(1, cartRows(6));
    }

    @Test void cartCrudFeedsDeliveryCheckoutAndProtectsOtherOwners() {
        var cart = carts.addToCart(4L, add(5, 2));
        var tea = cart.items().stream().filter(item -> item.food().id() == 5).findFirst().orElseThrow();
        assertNotNull(tea.id());
        assertEquals("ACTIVE", tea.food().status());
        var update = new UpdateCartItemRequest(3);
        carts.updateCartItem(4L, tea.id(), update);
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.removeCartItem(5L, tea.id())).code());
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.updateCartItem(5L, tea.id(), update)).code());
        carts.removeCartItem(4L, 2L);
        int before = stock(5);
        var order = service.create(CUSTOMER, new CreateOrderRequest(
                OrderType.DELIVERY, null, "Khách", "0900000004", "Địa chỉ", PaymentMethod.COD, null));
        assertEquals(3, order.items().stream().filter(item -> item.foodId() == 5).findFirst().orElseThrow().quantity());
        assertFalse(order.items().stream().anyMatch(item -> item.foodId() == 2));
        assertEquals(before - 3, stock(5));
        assertTrue(carts.getCart(4L).items().isEmpty());
        assertEquals(3, carts.getCart(5L).items().size());
    }

    @Test void cartShowsFoodThatStoppedSellingButCannotAddIt() {
        db.update("UPDATE foods SET status = 'INACTIVE' WHERE id = 2");
        var item = carts.getCart(4L).items().stream().filter(i -> i.food().id() == 2).findFirst().orElseThrow();
        assertEquals("INACTIVE", item.food().status());
        assertEquals("FOOD_UNAVAILABLE", assertThrows(BusinessException.class, () -> carts.addToCart(4L, add(2, 1))).code());
        assertEquals("FOOD_NOT_FOUND", assertThrows(BusinessException.class, () -> carts.addToCart(4L, add(999, 1))).code());
        assertEquals(1, db.queryForObject("SELECT quantity FROM cart_items WHERE cart_id = 1 AND food_id = 2", Integer.class));
    }

    @Test void cartTimestampsComeFromMysql() {
        db.update("DELETE FROM carts WHERE user_id = 6");
        carts.addToCart(6L, add(5, 1));
        var item = carts.getCart(6L).items().getFirst();
        var update = new UpdateCartItemRequest(4);
        carts.updateCartItem(6L, item.id(), update);
        carts.addToCart(6L, add(1, 1));
        carts.removeCartItem(6L, item.id());
        assertEquals(Boolean.TRUE, db.queryForObject("""
                SELECT updated_at >= created_at AND TIMESTAMPDIFF(SECOND, updated_at, NOW(6)) < 60
                FROM carts WHERE user_id = 6""", Boolean.class));
        assertEquals(Boolean.TRUE, db.queryForObject("""
                SELECT ci.updated_at >= ci.created_at AND TIMESTAMPDIFF(SECOND, ci.created_at, NOW(6)) < 60
                FROM cart_items ci JOIN carts c ON c.id = ci.cart_id WHERE c.user_id = 6""", Boolean.class));
    }

    @Test void quantityOverflowDoesNotChangeCart() {
        db.update("UPDATE cart_items SET quantity = ? WHERE id = 1", Integer.MAX_VALUE);
        var error = assertThrows(BusinessException.class, () -> carts.addToCart(4L, add(1, 1)));
        assertEquals(BusinessException.Type.INVALID, error.type());
        assertEquals(Integer.MAX_VALUE, db.queryForObject("SELECT quantity FROM cart_items WHERE id = 1", Integer.class));
    }

    @Test void cartWriteAndCheckoutRollBackTogether() {
        int before = stock(5);
        assertThrows(IllegalStateException.class, () -> transactions.executeWithoutResult(status -> {
            carts.addToCart(4L, add(5, 2));
            service.create(CUSTOMER, dineIn());
            throw new IllegalStateException("rollback cart and checkout");
        }));
        assertEquals(before, stock(5));
        assertEquals(3, carts.getCart(4L).items().size());
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    private enum CartAction { CHECKOUT, ADD_ONE, ADD_TWO, UPDATE, REMOVE }

    @ParameterizedTest(name = "{0} then {1}, initial quantity {2}")
    @CsvSource({
            // first, second, initial, second result, ordered qty (food 1/2), cart qty (food 1/2)
            "CHECKOUT, CHECKOUT, 1, EMPTY_CART,          1,0, 0,0",
            "CHECKOUT, ADD_TWO,  1, OK,                  1,0, 0,1",
            "ADD_TWO, CHECKOUT,  1, OK,                  1,1, 0,0",
            "CHECKOUT, UPDATE,   1, CART_ITEM_NOT_FOUND, 1,0, 0,0",
            "UPDATE, CHECKOUT,   1, OK,                  3,0, 0,0",
            "CHECKOUT, REMOVE,   1, CART_ITEM_NOT_FOUND, 1,0, 0,0",
            "REMOVE, CHECKOUT,   1, EMPTY_CART,          0,0, 0,0",
            "ADD_ONE, ADD_ONE,   0, OK,                  0,0, 2,0",
            "ADD_ONE, ADD_ONE,   1, OK,                  0,0, 3,0"
    })
    void cartWritersWaitForOwnerAndReadCommittedCart(CartAction first, CartAction second, int initial,
            String expectedResult, int orderedOne, int orderedTwo, int cartOne, int cartTwo) throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            for (int trial = 0; trial < 30; trial++) {
                db.update("DELETE FROM order_items");
                db.update("DELETE FROM orders");
                db.update("DELETE FROM carts WHERE user_id = 6");
                db.update("UPDATE foods SET stock_quantity = 10 WHERE id IN (1, 2)");
                if (initial > 0) carts.addToCart(6, add(1, initial));
                long line = db.queryForObject("""
                        SELECT COALESCE(MAX(i.id), 0) FROM cart_items i JOIN carts c ON c.id = i.cart_id
                        WHERE c.user_id = 6""", Long.class);
                boolean checkOtherUser = trial == 0;
                var waiting = transactions.execute(status -> {
                    performCartAction(first, line);
                    var connection = new CompletableFuture<Long>();
                    var result = workers.submit(() -> {
                        try {
                            transactions.executeWithoutResult(tx -> {
                                connection.complete(db.queryForObject("SELECT CONNECTION_ID()", Long.class));
                                performCartAction(second, line);
                            });
                            return "OK";
                        } catch (BusinessException error) {
                            return error.code();
                        }
                    });
                    try {
                        long id = connection.get(5, TimeUnit.SECONDS);
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        while (db.queryForList("SHOW FULL PROCESSLIST").stream().noneMatch(row ->
                                ((Number) row.get("Id")).longValue() == id
                                        && String.valueOf(row.get("Info")).contains("FROM users WHERE id =")
                                        && String.valueOf(row.get("Info")).contains("FOR UPDATE"))) {
                            assertFalse(result.isDone(), "Second command bypassed the owner lock");
                            assertTrue(System.nanoTime() < deadline, "Owner locking read not observed");
                            Thread.sleep(5);
                        }
                        if (checkOtherUser) {
                            workers.submit(() -> {
                                carts.getCart(6);
                                carts.addToCart(5, add(3, 1));
                            }).get(5, TimeUnit.SECONDS);
                        }
                    } catch (Exception error) {
                        throw new AssertionError("Could not observe competing transactions", error);
                    }
                    return result;
                });
                assertEquals(expectedResult, waiting.get(5, TimeUnit.SECONDS));
                assertEquals(1, cartRows(6));
                assertEquals(orderedOne > 0 ? 1 : 0, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
                for (int foodId : List.of(1, 2)) {
                    int ordered = foodId == 1 ? orderedOne : orderedTwo;
                    assertEquals(ordered, db.queryForObject(
                            "SELECT COALESCE(SUM(quantity), 0) FROM order_items WHERE food_id = ?", Integer.class, foodId));
                    assertEquals(10 - ordered, stock(foodId));
                    assertEquals(foodId == 1 ? cartOne : cartTwo, db.queryForObject("""
                            SELECT COALESCE(SUM(i.quantity), 0) FROM cart_items i JOIN carts c ON c.id = i.cart_id
                            WHERE c.user_id = 6 AND i.food_id = ?""", Integer.class, foodId));
                }
            }
        }
    }

    private void performCartAction(CartAction action, long line) {
        switch (action) {
            case CHECKOUT -> service.create(6, dineIn());
            case ADD_ONE -> carts.addToCart(6, add(1, 1));
            case ADD_TWO -> carts.addToCart(6, add(2, 1));
            case UPDATE -> carts.updateCartItem(6, line, new UpdateCartItemRequest(3));
            case REMOVE -> carts.removeCartItem(6, line);
        }
    }

    private static AddToCartRequest add(long foodId, int quantity) {
        return new AddToCartRequest(foodId, quantity);
    }

    private int stock(long id) { return db.queryForObject("SELECT stock_quantity FROM foods WHERE id = ?", Integer.class, id); }

    private int cartRows(long userId) {
        return db.queryForObject("SELECT COUNT(*) FROM carts WHERE user_id = ?", Integer.class, userId);
    }

    private BigDecimal total(long orderId) {
        return db.queryForObject("SELECT COALESCE(SUM(unit_price * quantity), 0) FROM order_items WHERE order_id = ?",
                BigDecimal.class, orderId);
    }
}
