package org.example;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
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
import org.springframework.dao.OptimisticLockingFailureException;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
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

    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("checkout_baseline").withInitScript("db/schema.sql");

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
        TestAuthKeys.register(properties);
    }

    @Autowired JdbcTemplate db;
    @Autowired OrderService orders;
    @Autowired TransactionTemplate transactions;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired TokenIssuer tokens;
    @MockitoSpyBean FoodService foods;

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
        var currentAttempt = coordinateAfterReservation();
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
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "byteme.baseline.checkout", matches = "true")
    void r2TwoCheckoutsOnSameCart() throws Exception {
        var currentAttempt = coordinateAfterReservation();
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (int trial = 1; trial <= TRIALS; trial++) {
                resetCheckout(5);
                addCartItem(AN, 1, 1);
                var race = race(workers, currentAttempt, AN, AN);
                var expected = new Snapshot(List.of(AN), List.of(new OrderLine(AN, 1, 1)), 4, 1, List.of());
                boolean matches = race.first().equals("COMMITTED") && race.second().equals("EMPTY_CART")
                        && race.after().equals(expected);
                logRace("R2", trial, AN, AN, race, matches);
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

    private ThreadLocal<Attempt> coordinateAfterReservation() {
        ThreadLocal<Attempt> currentAttempt = new ThreadLocal<>();
        // Pause after the real cart and stock reads, before the checkout can flush any changes.
        doAnswer(call -> {
            Object reserved = call.callRealMethod();
            var attempt = Objects.requireNonNull(currentAttempt.get());
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            attempt.connectionId = db.queryForObject("SELECT CONNECTION_ID()", Long.class);
            attempt.bothReserved.countDown();
            await(attempt.bothReserved, "both transactions to reserve");
            if (attempt.waitForFirst) {
                await(attempt.firstFinished, "the first transaction to finish");
            }
            return reserved;
        }).when(foodTarget()).reserveStock(anyLong(), anyInt());
        return currentAttempt;
    }

    private Race race(ExecutorService workers, ThreadLocal<Attempt> currentAttempt,
                      long firstCustomer, long secondCustomer) throws Exception {
        var bothReserved = new CountDownLatch(2);
        var firstFinished = new CountDownLatch(1);
        var first = new Attempt(bothReserved, firstFinished, false);
        var second = new Attempt(bothReserved, firstFinished, true);
        var firstResult = workers.submit(() -> {
            try {
                return checkout(currentAttempt, first, firstCustomer);
            } finally {
                firstFinished.countDown();
            }
        });
        var secondResult = workers.submit(() -> checkout(currentAttempt, second, secondCustomer));
        String firstOutcome = firstResult.get(2 * WAIT_SECONDS, TimeUnit.SECONDS);
        String secondOutcome = secondResult.get(2 * WAIT_SECONDS, TimeUnit.SECONDS);
        assertEquals("COMMITTED", firstOutcome, "The first transaction must commit in this schedule");
        assertNotNull(first.connectionId);
        assertNotNull(second.connectionId);
        assertNotEquals(first.connectionId, second.connectionId);
        return new Race(firstOutcome, secondOutcome, first.connectionId, second.connectionId, snapshot());
    }

    private String checkout(ThreadLocal<Attempt> currentAttempt, Attempt attempt, long customer) {
        currentAttempt.set(attempt);
        try {
            orders.create(customer, dineIn());
            return "COMMITTED";
        } catch (BusinessException error) {
            return error.code();
        } catch (OptimisticLockingFailureException error) {
            return error.getClass().getSimpleName() + ": " + error.getMostSpecificCause().getMessage();
        } finally {
            currentAttempt.remove();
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
            db.update("UPDATE foods SET stock_quantity = ? WHERE id = 1", firstStock);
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
        private final CountDownLatch bothReserved;
        private final CountDownLatch firstFinished;
        private final boolean waitForFirst;
        private Long connectionId;

        private Attempt(CountDownLatch bothReserved, CountDownLatch firstFinished, boolean waitForFirst) {
            this.bothReserved = bothReserved;
            this.firstFinished = firstFinished;
            this.waitForFirst = waitForFirst;
        }
    }

    private record OrderLine(long customer, long food, int quantity) {}
    private record CartLine(long customer, long food, int quantity) {}
    private record Snapshot(List<Long> orderCustomers, List<OrderLine> orderItems, int stock1, int stock2,
                            List<CartLine> cartItems) {}
    private record Race(String first, String second, long firstConnection, long secondConnection, Snapshot after) {}
}
