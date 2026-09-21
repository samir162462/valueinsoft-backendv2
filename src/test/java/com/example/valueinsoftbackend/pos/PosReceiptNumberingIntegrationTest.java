package com.example.valueinsoftbackend.pos;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.*;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.OrderDetails;
import com.example.valueinsoftbackend.Model.Response.CreateOrderResult;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Exercises the real receipt sequence and advisory lock SQL, never H2 substitutes. */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
public class PosReceiptNumberingIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static DbPosOrder orders;
    static TransactionTemplate transaction;

    @BeforeAll static void migrateFixture() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/receipt-fixture").load().migrate();
        orders = new DbPosOrder(new JdbcTemplate(dataSource), mock(DbInventoryProductTrackingRepository.class),
                mock(DbInventoryProductUnitRepository.class), mock(DbInventoryStockMovementRepository.class));
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }
    @Test void testFirstReceiptGeneration() {
        Order first = order(UUID.randomUUID().toString());
        CreateOrderResult result = transaction.execute(status -> orders.addOrder(first, 9999));
        assertNotNull(result);
        assertFalse(result.idempotencyHit());
        assertNotNull(result.receiptNumber());
        assertTrue(result.receiptNumber().contains("1082000001"));

        CreateOrderResult replay = transaction.execute(status -> orders.addOrder(first, 9999));
        assertNotNull(replay);
        assertTrue(replay.idempotencyHit());
        assertEquals(result.orderId(), replay.orderId());
        assertEquals(result.receiptNumber(), replay.receiptNumber());

        CreateOrderResult next = transaction.execute(status -> orders.addOrder(order(UUID.randomUUID().toString()), 9999));
        assertNotNull(next);
        assertFalse(next.idempotencyHit());
        assertTrue(next.receiptNumber().contains("1082000002"), "Replay must not consume a sequence number");
    }
    private Order order(String key) {
        ArrayList<OrderDetails> details = new ArrayList<>(List.of(
                new OrderDetails(0, 1, "Service", 1, 100, 100, 0, 0, List.of(), List.of())));
        Order order = new Order(0, new Timestamp(System.currentTimeMillis()), "Test", "Direct",
                0, 100, "user", 1082, 1, 100, 0, details);
        order.setIdempotencyKey(key);
        return order;
    }
}
