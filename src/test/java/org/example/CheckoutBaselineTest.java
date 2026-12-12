package org.example;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.example.common.BusinessException;
import org.example.dto.AddToCartRequest;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.example.dto.UpdateCartItemRequest;
import org.example.entity.Cart;
import org.example.repository.CartRepository;
import org.example.repository.FoodRepository;
import org.example.service.CartService;
import org.example.service.FoodService;
import org.example.service.OrderService;
import org.example.service.TokenIssuer;
import org.example.shared.api.AuthenticatedUser;
import org.example.shared.api.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.example.OrderServiceTest.dineIn;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class CheckoutBaselineTest {
    private static final int TRIALS = 30;
    private static final int WAIT_SECONDS = 10;
    private static final long AN = 4;
    private static final long BINH = 5;
    private static final String COMMITTED = "COMMITTED";
    private static final BigDecimal ORIGINAL_PRICE = new BigDecimal("65000.00");
    private static final BigDecimal ADMIN_PRICE = new BigDecimal("70000.00");
    private static final String ORIGINAL_DESCRIPTION = "Mô tả baseline";
    private static final String ADMIN_DESCRIPTION = "Mô tả cập nhật";

    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("checkout_baseline").withInitScript("db/schema.sql");

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
        properties.add("spring.datasource.hikari.connection-init-sql",
                () -> "SET time_zone = '+00:00', innodb_lock_wait_timeout = 2");
        TestAuthKeys.register(properties);
    }

    @Autowired JdbcTemplate db;
    @Autowired OrderService orders;
    @Autowired CartRepository cartRows;
    @Autowired FoodRepository foodRows;
    @Autowired TransactionTemplate transactions;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired TokenIssuer tokens;
    @MockitoSpyBean FoodService foods;
    @MockitoSpyBean CartService carts;

    @BeforeEach void seed() {
        for (String table : List.of("order_items", "orders", "cart_items", "carts", "foods", "categories", "users")) {
            db.update("DELETE FROM " + table);
        }
        new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql"))
                .execute(Objects.requireNonNull(db.getDataSource()));
        System.out.println("T02 environment " + db.queryForMap(
                "SELECT VERSION() AS mysql, @@transaction_isolation AS isolation, @@sql_mode AS sql_mode"));
    }

    @Test
    @EnabledIfSystemProperty(named = "byteme.baseline.checkout", matches = "true")
    void r1TwoCustomersCheckoutLastServing() throws Exception {
        var currentAttempt = coordinateBeforeStockLocks();
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            r1Trials(workers, currentAttempt, AN, BINH);
            r1Trials(workers, currentAttempt, BINH, AN);
        }
    }

    private void r1Trials(ExecutorService workers, ThreadLocal<Attempt> currentAttempt,
                          long firstCustomer, long secondCustomer) throws Exception {
        for (int trial = 1; trial <= TRIALS; trial++) {
            resetCheckout(1);
            addCartItem(AN, 1, 1);
            addCartItem(BINH, 1, 1);
            var race = race(workers, currentAttempt, firstCustomer, secondCustomer);
            var expected = new Snapshot(List.of(firstCustomer), List.of(new OrderLine(firstCustomer, 1, 1)),
                    0, 1, List.of(new CartLine(secondCustomer, 1, 1)));
            boolean matches = race.first().equals("COMMITTED") && race.second().equals("INSUFFICIENT_STOCK")
                    && race.after().equals(expected);
            logRace("R1", trial, firstCustomer, secondCustomer, race, matches);
            assertTrue(matches, race::toString);
        }
    }

    @Test void reverseCartWaitsOnLowerFoodIdBeforeLockingHigherId() throws Exception {
        resetCheckout(1);
        addCartItem(AN, 1, 1);
        addCartItem(BINH, 2, 1);
        addCartItem(BINH, 1, 1);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var waiting = transactions.execute(tx -> {
                orders.create(AN, dineIn());
                var connection = new CompletableFuture<Long>();
                var result = worker.submit(() -> assertThrows(BusinessException.class,
                        () -> transactions.executeWithoutResult(other -> {
                            connection.complete(db.queryForObject("SELECT CONNECTION_ID()", Long.class));
                            orders.create(BINH, dineIn());
                        })).code());
                try {
                    long id = connection.get(WAIT_SECONDS, TimeUnit.SECONDS);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
                    while (db.queryForList("SHOW FULL PROCESSLIST").stream().noneMatch(row ->
                            ((Number) row.get("Id")).longValue() == id
                                    && String.valueOf(row.get("Info")).contains(" from foods ")
                                    && String.valueOf(row.get("Info")).contains(" for update"))) {
                        assertFalse(result.isDone(), "Second checkout bypassed the held stock lock");
                        assertTrue(System.nanoTime() < deadline, "Food locking read not observed");
                        Thread.sleep(5);
                    }
                } catch (Exception error) {
                    throw new AssertionError("Could not observe the waiting checkout", error);
                }
                // B's first cart line is food 2. It must still be free while B is waiting on food 1.
                assertEquals(2L, db.queryForObject("SELECT id FROM foods WHERE id = 2 FOR UPDATE NOWAIT", Long.class));
                return result;
            });
            assertEquals("INSUFFICIENT_STOCK", waiting.get(WAIT_SECONDS, TimeUnit.SECONDS));
        }
        assertEquals(new Snapshot(List.of(AN), List.of(new OrderLine(AN, 1, 1)), 0, 1,
                List.of(new CartLine(BINH, 2, 1), new CartLine(BINH, 1, 1))), snapshot());
    }

    @Test
    @EnabledIfSystemProperty(named = "byteme.baseline.checkout", matches = "true")
    void r2TwoCheckoutsOnSameCart() throws Exception {
        // Release both callers before the owner lock; only one can reach stock reservation.
        var checkout = new Operation(() -> {}, () -> orders.create(AN, dineIn()));
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (int trial = 1; trial <= TRIALS; trial++) {
                resetCheckout(5);
                addCartItem(AN, 1, 1);
                var race = overlap(workers, checkout, checkout, false);
                var expected = new Snapshot(List.of(AN), List.of(new OrderLine(AN, 1, 1)), 4, 1, List.of());
                boolean matches = List.of(race.first(), race.second()).containsAll(List.of(COMMITTED, "EMPTY_CART"))
                        && race.after().equals(expected);
                logRace("R2", trial, AN, AN, race, matches);
                assertTrue(matches, race::toString);
            }
        }
    }

    @Test void r3InsufficientQuantityOnSecondItemRollsBackCheckout() throws Exception {
        resetCheckout(5);
        addCartItem(AN, 1, 1);
        addCartItem(AN, 2, 2);
        var before = snapshot();
        List<Long> successfulReservations = new ArrayList<>();
        doAnswer(call -> {
            FoodDto reserved = (FoodDto) call.callRealMethod();
            successfulReservations.add(call.getArgument(0));
            return reserved;
        }).when(foodTarget()).reserveStock(anyLong(), anyInt());

        var token = tokens.issue(new AuthenticatedUser(Long.toString(AN), Role.CUSTOMER));
        var response = http.perform(post("/api/orders")
                .header("Authorization", "Bearer " + token.value())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(dineIn())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"))
                .andReturn().getResponse();
        var after = snapshot();
        System.out.printf("T02 R3 trial=1 HTTP=%d code=INSUFFICIENT_STOCK reservedBeforeRollback=%s before=%s after=%s%n",
                response.getStatus(), successfulReservations, before, after);
        assertAll(
                () -> assertEquals(List.of(1L), successfulReservations),
                () -> assertEquals(before, after));
    }

    @Test
    @EnabledIfSystemProperty(named = "byteme.baseline.checkout", matches = "true")
    void r6CartMutationOverlapsCheckout() throws Exception {
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (CartChange change : CartChange.values()) {
                for (boolean checkoutFirst : List.of(true, false)) {
                    for (int trial = 1; trial <= TRIALS; trial++) {
                        resetCheckout(5);
                        addCartItem(AN, 1, 1);
                        long lineId = db.queryForObject("SELECT id FROM cart_items", Long.class);
                        var checkout = new Operation(() -> readCart(AN), () -> orders.create(AN, dineIn()));
                        var edit = new Operation(() -> readCart(AN), () -> changeCart(change, lineId));
                        var race = checkoutFirst ? overlap(workers, checkout, edit, true)
                                : overlap(workers, edit, checkout, true);
                        String checkoutResult = checkoutFirst ? race.first() : race.second();
                        String editResult = checkoutFirst ? race.second() : race.first();
                        boolean matches = matchesSerialCartChange(change, checkoutResult, editResult, race.after());
                        System.out.printf("T02 R6 change=%s checkoutFirst=%s trial=%d serialMatch=%s %s%n",
                                change, checkoutFirst, trial, matches, race);
                    }
                }
            }
        }
    }

    private void changeCart(CartChange change, long lineId) {
        switch (change) {
            case ADD -> carts.addToCart(AN, new AddToCartRequest(2L, 1));
            case UPDATE -> carts.updateCartItem(AN, lineId, new UpdateCartItemRequest(3));
            case REMOVE -> carts.removeCartItem(AN, lineId);
        }
    }

    private static boolean matchesSerialCartChange(CartChange change, String checkout, String edit, Snapshot after) {
        var singleItem = List.of(new OrderLine(AN, 1, 1));
        var noCart = new Snapshot(List.of(AN), singleItem, 4, 1, List.of());
        if (change == CartChange.ADD) {
            var checkoutThenAdd = new Snapshot(List.of(AN), singleItem, 4, 1,
                    List.of(new CartLine(AN, 2, 1)));
            var addThenCheckout = new Snapshot(List.of(AN), List.of(new OrderLine(AN, 1, 1),
                    new OrderLine(AN, 2, 1)), 4, 0, List.of());
            return COMMITTED.equals(checkout) && COMMITTED.equals(edit)
                    && (after.equals(checkoutThenAdd) || after.equals(addThenCheckout));
        }
        if (COMMITTED.equals(checkout) && "CART_ITEM_NOT_FOUND".equals(edit) && after.equals(noCart)) {
            return true;
        }
        return switch (change) {
            case UPDATE -> COMMITTED.equals(checkout) && COMMITTED.equals(edit)
                    && after.equals(new Snapshot(List.of(AN), List.of(new OrderLine(AN, 1, 3)), 2, 1, List.of()));
            case REMOVE -> "EMPTY_CART".equals(checkout) && COMMITTED.equals(edit)
                    && after.equals(new Snapshot(List.of(), List.of(), 5, 1, List.of()));
            case ADD -> throw new IllegalArgumentException("ADD uses a separate fixture");
        };
    }

    @Test
    @EnabledIfSystemProperty(named = "byteme.baseline.checkout", matches = "true")
    void r7AdminChangesOverlapStockReservationAndRelease() throws Exception {
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (AdminChange change : AdminChange.values()) {
                for (boolean cancel : List.of(false, true)) {
                    for (boolean adminFirst : List.of(true, false)) {
                        for (int trial = 1; trial <= TRIALS; trial++) {
                            r7Trial(workers, change, cancel, adminFirst, trial);
                        }
                    }
                }
            }
        }
    }

    private void r7Trial(ExecutorService workers, AdminChange change, boolean cancel,
                         boolean adminFirst, int trial) throws Exception {
        resetCheckout(5);
        addCartItem(AN, 1, 1);
        long orderToCancel = cancel ? orders.create(AN, dineIn()).id() : 0;
        Runnable read = () -> foodRows.findById(1L).orElseThrow();
        var admin = new Operation(read, () -> changeFood(change));
        var stockChange = new Operation(read, () -> {
            if (cancel) {
                orders.cancel(AN, orderToCancel);
            } else {
                orders.create(AN, dineIn());
            }
        });
        var race = adminFirst ? overlap(workers, admin, stockChange, true) : overlap(workers, stockChange, admin, true);
        var food = db.queryForMap("SELECT price, description, status FROM foods WHERE id = 1");
        var orderSnapshots = db.query("""
                SELECT o.status, o.cancelled_at IS NOT NULL AS cancelled, i.unit_price
                FROM orders o JOIN order_items i ON i.order_id = o.id ORDER BY o.id, i.id
                """, (row, index) -> new PricedOrder(row.getString(1), row.getBoolean(2), row.getBigDecimal(3)));
        int initialStock = cancel ? 4 : 5;
        int delta = cancel ? 1 : -1;
        boolean blocked = !cancel && adminFirst && change == AdminChange.DEACTIVATE;
        int expectedStock = switch (change) {
            case DETAILS -> initialStock + delta;
            case ABSOLUTE_STOCK -> adminFirst ? 9 + delta : 9;
            case DEACTIVATE -> blocked ? initialStock : initialStock + delta;
        };
        String expectedStatus = change == AdminChange.DEACTIVATE ? "INACTIVE" : "ACTIVE";
        BigDecimal expectedPrice = change == AdminChange.DEACTIVATE ? ORIGINAL_PRICE : ADMIN_PRICE;
        String expectedDescription = change == AdminChange.DEACTIVATE ? ORIGINAL_DESCRIPTION : ADMIN_DESCRIPTION;
        BigDecimal expectedOrderPrice = cancel || !adminFirst ? ORIGINAL_PRICE : expectedPrice;
        String orderStatus = cancel ? "CANCELLED" : "PENDING";
        String stockOutcome = adminFirst ? race.second() : race.first();
        String adminOutcome = adminFirst ? race.first() : race.second();
        boolean orderMatches = blocked ? orderSnapshots.isEmpty()
                : orderSnapshots.equals(List.of(new PricedOrder(orderStatus, cancel, expectedOrderPrice)));
        var expectedCart = blocked ? List.of(new CartLine(AN, 1, 1)) : List.of();
        boolean matches = COMMITTED.equals(adminOutcome)
                && (blocked ? "FOOD_UNAVAILABLE" : COMMITTED).equals(stockOutcome)
                && race.after().stock1() == expectedStock && expectedStatus.equals(food.get("status"))
                && expectedPrice.equals(food.get("price")) && expectedDescription.equals(food.get("description"))
                && race.after().cartItems().equals(expectedCart)
                && orderMatches;
        System.out.printf("T02 R7 change=%s cancel=%s adminFirst=%s trial=%d commitOrderMatch=%s expectedStock=%d "
                        + "food=%s orderSnapshots=%s %s%n",
                change, cancel, adminFirst, trial, matches, expectedStock, food, orderSnapshots, race);
        assertTrue(matches, race::toString);
    }

    private void changeFood(AdminChange change) {
        if (change == AdminChange.DEACTIVATE) {
            foods.deleteFood(1L);
        } else {
            Integer stockQuantity = change == AdminChange.ABSOLUTE_STOCK ? 9 : null;
            foods.updateFood(1L, new FoodRequest(1L, "Phở bò tái", ADMIN_DESCRIPTION, ADMIN_PRICE,
                    null, stockQuantity, null));
        }
    }

    @Test void repeatedStockChangesKeepPendingEditsInTheSameTransaction() {
        resetCheckout(5);
        transactions.executeWithoutResult(tx -> {
            changeFood(AdminChange.ABSOLUTE_STOCK);
            assertEquals(7, foods.reserveStock(1, 2).stockQuantity());
            foods.releaseStock(1, 1);
        });
        assertEquals(8, stock(1));
        assertEquals(ADMIN_PRICE, foods.getFoodById(1L).price());
        assertEquals("FOOD_NOT_FOUND", assertThrows(BusinessException.class,
                () -> foods.deleteFood(999L)).code());
    }

    @Test void r9CheckoutRollsBackAfterOrderWriteAndAfterCartClear() {
        var target = AopTestUtils.<CartService>getUltimateTargetObject(carts);
        for (boolean afterClear : List.of(false, true)) {
            resetCheckout(5);
            addCartItem(AN, 1, 1);
            var before = snapshot();
            Long cartBefore = db.queryForObject("SELECT id FROM carts WHERE user_id = ?", Long.class, AN);
            var failure = new IllegalStateException("T02 fault at cart clear, afterClear=" + afterClear);
            doAnswer(call -> {
                assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
                assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class));
                if (afterClear) {
                    call.callRealMethod();
                    assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM cart_items", Integer.class));
                    assertEquals(4, stock(1));
                } else {
                    assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM cart_items", Integer.class));
                }
                throw failure;
            }).when(target).clearCheckedOutCart(any(Cart.class));

            assertSame(failure, assertThrows(IllegalStateException.class, () -> orders.create(AN, dineIn())));
            var after = snapshot();
            assertEquals(before, after);
            assertEquals(cartBefore, db.queryForObject("SELECT id FROM carts WHERE user_id = ?", Long.class, AN));
            System.out.printf("T02 R9 afterClear=%s rollback=true before=%s after=%s%n", afterClear, before, after);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "byteme.baseline.checkout", matches = "true")
    void r11CheckoutsWithOppositeItemOrders() throws Exception {
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (String schedule : List.of("AN_FIRST", "BINH_FIRST", "SIMULTANEOUS")) {
                for (int trial = 1; trial <= TRIALS; trial++) {
                    resetCheckout(5);
                    db.update("UPDATE foods SET stock_quantity = 5 WHERE id = 2");
                    addCartItem(AN, 1, 1);
                    addCartItem(AN, 2, 1);
                    addCartItem(BINH, 2, 1);
                    addCartItem(BINH, 1, 1);
                    var an = checkoutWithStockRead(AN, 1, 2);
                    var binh = checkoutWithStockRead(BINH, 2, 1);
                    var race = "BINH_FIRST".equals(schedule) ? overlap(workers, binh, an, true)
                            : overlap(workers, an, binh, "AN_FIRST".equals(schedule));
                    boolean snapshotsMatch = race.after().orderCustomers().stream().allMatch(customer ->
                            itemOrder(race.after(), customer).equals(customer == AN ? List.of(1L, 2L) : List.of(2L, 1L)));
                    int committed = race.after().orderCustomers().size();
                    boolean stockMatches = race.after().stock1() == 5 - committed
                            && race.after().stock2() == 5 - committed;
                    System.out.printf("T02 R11 schedule=%s trial=%d committedSnapshotsMatch=%s stockMatches=%s %s%n",
                            schedule, trial, snapshotsMatch, stockMatches, race);
                    assertEquals(COMMITTED, race.first(), race::toString);
                    assertEquals(COMMITTED, race.second(), race::toString);
                    assertEquals(2, committed);
                    assertTrue(snapshotsMatch && stockMatches && race.after().cartItems().isEmpty(), race::toString);
                }
            }
        }
    }

    private Operation checkoutWithStockRead(long customer, long firstFood, long secondFood) {
        return new Operation(() -> {
            foodRows.findById(firstFood).orElseThrow();
            foodRows.findById(secondFood).orElseThrow();
        }, () -> orders.create(customer, dineIn()));
    }

    private static List<Long> itemOrder(Snapshot snapshot, long customer) {
        return snapshot.orderItems().stream().filter(line -> line.customer() == customer).map(OrderLine::food).toList();
    }

    @Test
    @EnabledIfSystemProperty(named = "byteme.baseline.checkout", matches = "true")
    void r12ConcurrentFirstAddAndIncrement() throws Exception {
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (boolean firstAdd : List.of(true, false)) {
                for (int trial = 1; trial <= TRIALS; trial++) {
                    resetCheckout(5);
                    if (firstAdd) {
                        db.update("DELETE FROM carts WHERE user_id = ?", AN);
                    } else {
                        db.update("INSERT INTO carts (user_id) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM carts WHERE user_id = ?)",
                                AN, AN);
                        addCartItem(AN, 1, 1);
                    }
                    var add = new Operation(() -> readCart(AN), () -> carts.addToCart(AN, new AddToCartRequest(1L, 1)));
                    var race = overlap(workers, add, add, true);
                    int cartCount = db.queryForObject("SELECT COUNT(*) FROM carts WHERE user_id = ?", Integer.class, AN);
                    int successfulAdds = (COMMITTED.equals(race.first()) ? 1 : 0) + (COMMITTED.equals(race.second()) ? 1 : 0);
                    boolean quantityMatches = cartCount == 1 && race.after().cartItems()
                            .equals(List.of(new CartLine(AN, 1, successfulAdds + (firstAdd ? 0 : 1))));
                    System.out.printf("T02 R12 firstAdd=%s trial=%d cartCount=%d successfulAdds=%d quantityMatches=%s %s%n",
                            firstAdd, trial, cartCount, successfulAdds, quantityMatches, race);
                }
            }
        }
    }

    private void readCart(long userId) {
        // Load the same managed collection the service will use during the transaction.
        cartRows.findByUserId(userId).ifPresent(cart -> cart.getItems().size());
    }

    private Race overlap(ExecutorService workers, Operation firstOperation, Operation secondOperation,
                         boolean orderedWrites) throws Exception {
        return observeRace(workers, attempt -> runOperation(firstOperation, attempt),
                attempt -> runOperation(secondOperation, attempt), orderedWrites);
    }

    private Race observeRace(ExecutorService workers, Function<Attempt, String> firstWork,
                             Function<Attempt, String> secondWork, boolean orderedWrites) throws Exception {
        var bothReady = new CountDownLatch(2);
        var firstFinished = new CountDownLatch(1);
        var first = new Attempt(bothReady, firstFinished, false);
        var second = new Attempt(bothReady, firstFinished, orderedWrites);
        var firstResult = workers.submit(() -> {
            try {
                return firstWork.apply(first);
            } finally {
                firstFinished.countDown();
            }
        });
        var secondResult = workers.submit(() -> secondWork.apply(second));
        String firstOutcome = firstResult.get(2 * WAIT_SECONDS, TimeUnit.SECONDS);
        String secondOutcome = secondResult.get(2 * WAIT_SECONDS, TimeUnit.SECONDS);
        assertNotNull(first.connectionId);
        assertNotNull(second.connectionId);
        assertNotEquals(first.connectionId, second.connectionId);
        return new Race(firstOutcome, secondOutcome, first.connectionId, second.connectionId, snapshot());
    }

    private String runOperation(Operation operation, Attempt attempt) {
        try {
            transactions.executeWithoutResult(status -> {
                operation.read().run();
                reachBarrier(attempt, "both transactions to read");
                operation.write().run();
            });
            return COMMITTED;
        } catch (BusinessException error) {
            return error.code();
        } catch (OptimisticLockingFailureException | PessimisticLockingFailureException
                 | DataIntegrityViolationException error) {
            Throwable cause = error.getMostSpecificCause();
            String sql = cause instanceof SQLException sqlError ? " MySQL=" + sqlError.getErrorCode() : "";
            return error.getClass().getSimpleName() + sql + ": " + cause.getMessage();
        }
    }

    private ThreadLocal<Attempt> coordinateBeforeStockLocks() {
        ThreadLocal<Attempt> currentAttempt = new ThreadLocal<>();
        // Both carts have been read. Release the contenders before they acquire the shared food row.
        doAnswer(call -> {
            reachBarrier(Objects.requireNonNull(currentAttempt.get()), "both checkouts to request stock");
            return call.callRealMethod();
        }).when(foodTarget()).lockStockRows(anyCollection());
        return currentAttempt;
    }

    private Race race(ExecutorService workers, ThreadLocal<Attempt> currentAttempt,
                      long firstCustomer, long secondCustomer) throws Exception {
        var race = observeRace(workers, attempt -> checkout(currentAttempt, attempt, firstCustomer),
                attempt -> checkout(currentAttempt, attempt, secondCustomer), true);
        assertEquals(COMMITTED, race.first(), "The first transaction must commit in this schedule");
        return race;
    }

    private String checkout(ThreadLocal<Attempt> currentAttempt, Attempt attempt, long customer) {
        currentAttempt.set(attempt);
        try {
            orders.create(customer, dineIn());
            return COMMITTED;
        } catch (BusinessException error) {
            return error.code();
        } catch (OptimisticLockingFailureException error) {
            return error.getClass().getSimpleName() + ": " + error.getMostSpecificCause().getMessage();
        } finally {
            currentAttempt.remove();
        }
    }

    private void reachBarrier(Attempt attempt, String event) {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        attempt.connectionId = db.queryForObject("SELECT CONNECTION_ID()", Long.class);
        attempt.bothReady.countDown();
        try {
            await(attempt.bothReady, event);
            if (attempt.waitForFirst) {
                await(attempt.firstFinished, "the first transaction to finish");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while coordinating " + event, error);
        }
    }

    private static void await(CountDownLatch latch, String event) throws InterruptedException {
        assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "Timed out waiting for " + event);
    }

    private static void logRace(String caseId, int trial, long first, long second, Race race, boolean matches) {
        // These baseline probes record known discrepancies without making them the regression oracle.
        System.out.printf("T02 %s trial=%d firstCustomer=%d secondCustomer=%d matchesExpected=%s %s%n",
                caseId, trial, first, second, matches, race);
    }

    private FoodService foodTarget() {
        return AopTestUtils.getUltimateTargetObject(foods);
    }

    private void resetCheckout(int firstStock) {
        transactions.executeWithoutResult(status -> {
            db.update("DELETE FROM order_items");
            db.update("DELETE FROM orders");
            db.update("DELETE FROM cart_items");
            db.update("UPDATE foods SET stock_quantity = ?, price = ?, description = ?, status = 'ACTIVE' WHERE id = 1",
                    firstStock, ORIGINAL_PRICE, ORIGINAL_DESCRIPTION);
            db.update("UPDATE foods SET stock_quantity = 1 WHERE id = 2");
        });
    }

    private void addCartItem(long userId, long foodId, int quantity) {
        assertEquals(1, db.update("""
                INSERT INTO cart_items (cart_id, food_id, quantity)
                SELECT id, ?, ? FROM carts WHERE user_id = ?
                """, foodId, quantity, userId));
    }

    private Snapshot snapshot() {
        return transactions.execute(status -> new Snapshot(
                db.queryForList("SELECT user_id FROM orders ORDER BY id", Long.class),
                db.query("""
                        SELECT o.user_id, i.food_id, i.quantity FROM order_items i JOIN orders o ON o.id = i.order_id
                        ORDER BY o.id, i.id
                        """, (rs, row) -> new OrderLine(rs.getLong(1), rs.getLong(2), rs.getInt(3))),
                stock(1), stock(2), db.query("""
                        SELECT c.user_id, i.food_id, i.quantity FROM cart_items i JOIN carts c ON c.id = i.cart_id
                        ORDER BY c.user_id, i.id
                        """, (rs, row) -> new CartLine(rs.getLong(1), rs.getLong(2), rs.getInt(3)))));
    }

    private int stock(long foodId) {
        return db.queryForObject("SELECT stock_quantity FROM foods WHERE id = ?", Integer.class, foodId);
    }

    private static final class Attempt {
        private final CountDownLatch bothReady;
        private final CountDownLatch firstFinished;
        private final boolean waitForFirst;
        private Long connectionId;

        private Attempt(CountDownLatch bothReady, CountDownLatch firstFinished, boolean waitForFirst) {
            this.bothReady = bothReady;
            this.firstFinished = firstFinished;
            this.waitForFirst = waitForFirst;
        }
    }

    private enum OrderAction { CUSTOMER_CANCEL, EMPLOYEE_CANCEL, CONFIRM }

    private void applyOrderAction(OrderAction action, long id) {
        switch (action) {
            case CUSTOMER_CANCEL -> orders.cancel(AN, id);
            case EMPLOYEE_CANCEL -> orders.updateStatus(2L, id, org.example.entity.OrderStatus.CANCELLED);
            case CONFIRM -> orders.confirm(2L, id);
        }
    }

    @Test void r4AndR5OrderWritersRecheckStatusAfterWaiting() throws Exception {
        try (var worker = Executors.newSingleThreadExecutor()) {
            for (var first : OrderAction.values()) {
                for (var second : OrderAction.values()) {
                    if (first == second && first != OrderAction.CUSTOMER_CANCEL) continue;
                    for (int trial = 0; trial < TRIALS; trial++) {
                        resetCheckout(5);
                        addCartItem(AN, 1, 1);
                        long id = orders.create(AN, dineIn()).id();
                        db.update("UPDATE foods SET status = 'INACTIVE' WHERE id = 1");
                        var connection = new CompletableFuture<Long>();
                        var waiting = transactions.execute(tx -> {
                            applyOrderAction(first, id);
                            var result = worker.submit(() -> {
                                try {
                                    transactions.executeWithoutResult(other -> {
                                        connection.complete(db.queryForObject("SELECT CONNECTION_ID()", Long.class));
                                        applyOrderAction(second, id);
                                    });
                                    return COMMITTED;
                                } catch (BusinessException error) {
                                    return error.code();
                                }
                            });
                            try {
                                long thread = connection.get(WAIT_SECONDS, TimeUnit.SECONDS);
                                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
                                while (db.queryForList("SHOW FULL PROCESSLIST").stream().noneMatch(row ->
                                        ((Number) row.get("Id")).longValue() == thread
                                                && String.valueOf(row.get("Info")).contains(" from orders ")
                                                && String.valueOf(row.get("Info")).contains(" for update"))) {
                                    assertFalse(result.isDone());
                                    assertTrue(System.nanoTime() < deadline, "Order locking read not observed");
                                    Thread.sleep(5);
                                }
                            } catch (Exception error) {
                                throw new AssertionError(error);
                            }
                            return result;
                        });
                        boolean confirmed = first == OrderAction.CONFIRM;
                        boolean cancelled = !confirmed || second == OrderAction.EMPLOYEE_CANCEL;
                        assertEquals(confirmed && cancelled ? COMMITTED : "INVALID_ORDER_TRANSITION",
                                waiting.get(WAIT_SECONDS, TimeUnit.SECONDS));
                        var order = orders.get(AN, Role.CUSTOMER, id);
                        assertEquals(cancelled ? "CANCELLED" : "CONFIRMED", order.status().name());
                        assertEquals(confirmed ? 2L : null, order.confirmedBy());
                        assertEquals(confirmed, order.confirmedAt() != null);
                        assertEquals(cancelled, order.cancelledAt() != null);
                        assertEquals(cancelled ? 5 : 4, stock(1));
                    }
                    System.out.printf("T09 %s then %s passed %d trials%n", first, second, TRIALS);
                }
            }
        }
    }

    @Test void r10OrderLockTimeoutReturnsConflictAndRollsBack() throws Exception {
        resetCheckout(5);
        addCartItem(AN, 1, 1);
        long id = orders.create(AN, dineIn()).id();
        var before = snapshot();
        var token = tokens.issue(new AuthenticatedUser(Long.toString(AN), Role.CUSTOMER));
        try (var worker = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(holder -> {
                db.queryForObject("SELECT id FROM orders WHERE id = ? FOR UPDATE", Long.class, id);
                var response = worker.submit(() -> http.perform(delete("/api/orders/{id}", id)
                        .header("Authorization", "Bearer " + token.value()))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE")));
                try {
                    response.get(WAIT_SECONDS, TimeUnit.SECONDS);
                } catch (Exception error) {
                    throw new AssertionError(error);
                }
            });
        }
        assertEquals(before, snapshot());
        var pending = orders.get(AN, Role.CUSTOMER, id);
        assertEquals("PENDING", pending.status().name());
        assertNull(pending.cancelledAt());
        orders.cancel(AN, id);
        assertEquals(5, stock(1));
    }

    private enum CartChange { ADD, UPDATE, REMOVE }
    private enum AdminChange { DETAILS, ABSOLUTE_STOCK, DEACTIVATE }
    private record Operation(Runnable read, Runnable write) {}
    private record PricedOrder(String status, boolean cancelled, BigDecimal unitPrice) {}
    private record OrderLine(long customer, long food, int quantity) {}
    private record CartLine(long customer, long food, int quantity) {}
    private record Snapshot(List<Long> orderCustomers, List<OrderLine> orderItems, int stock1, int stock2,
                            List<CartLine> cartItems) {}
    private record Race(String first, String second, long firstConnection, long secondConnection, Snapshot after) {}
}
