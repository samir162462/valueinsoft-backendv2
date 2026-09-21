package com.example.valueinsoftbackend.customerbehavior.repository;

import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorConfig;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerSegment;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


@Tag("external-services")
@EnabledIfSystemProperty(named = "vls.local.postgres.url", matches = ".+")
class CustomerBehaviorRepositoryPostgresEquivalenceTest {

    @Test
    void sqlSearchMatchesLegacySegmentSortSearchCountAndPagingSemantics() {
        String databaseUrl = System.getProperty("vls.local.postgres.url", "");
        if (!databaseUrl.matches("jdbc:postgresql://[^/]+/notif_[A-Za-z0-9_-]+(?:\\?.*)?$")) {
            throw new IllegalStateException("Test database name must start with notif_; application databases are refused");
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                System.getProperty("vls.local.postgres.url"),
                System.getProperty("vls.local.postgres.user", "postgres"),
                System.getProperty("vls.local.postgres.password", ""));
        org.flywaydb.core.Flyway.configure().dataSource(dataSource)
                .locations("classpath:db/migration").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT to_regclass('public.\"Branch\"') IS NOT NULL", Boolean.class)),
                "The disposable PostgreSQL target must have the application public schema");

        int companyId = 700_000_000 + ThreadLocalRandom.current().nextInt(100_000_000);
        int branchId = 77;
        String schema = "c_" + companyId;
        try {
            createFixture(jdbc, schema, branchId);
            CustomerBehaviorRepository repository = new CustomerBehaviorRepository(
                    new NamedParameterJdbcTemplate(dataSource), dataSource, 50);
            CustomerBehaviorQueryScope scope = new CustomerBehaviorQueryScope(
                    companyId,
                    List.of(branchId),
                    LocalDate.of(2026, 5, 1),
                    LocalDate.of(2026, 8, 19),
                    Timestamp.valueOf("2026-05-01 00:00:00"),
                    Timestamp.valueOf("2026-08-20 00:00:00"));

            CustomerBehaviorMetricPage first = repository.searchCustomerMetrics(
                    scope, criteria(null, 0, null, 0, 2,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false));
            CustomerBehaviorMetricPage second = repository.searchCustomerMetrics(
                    scope, criteria(null, 0, null, 1, 2,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false));
            assertEquals(List.of(1L, 2L), ids(first));
            assertEquals(List.of(4L, 3L), ids(second));
            assertEquals(4, first.total());
            assertEquals(2, first.totalPages());

            assertEquals(List.of(1L), ids(repository.searchCustomerMetrics(
                    scope, criteria(CustomerSegment.VIP, 0, null, 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false))));
            assertEquals(List.of(1L), ids(repository.searchCustomerMetrics(
                    scope, criteria(CustomerSegment.LOYAL, 0, null, 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false))));
            assertEquals(List.of(2L), ids(repository.searchCustomerMetrics(
                    scope, criteria(CustomerSegment.AT_RISK, 0, null, 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false))));
            assertEquals(List.of(3L), ids(repository.searchCustomerMetrics(
                    scope, criteria(CustomerSegment.NEW, 0, null, 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false))));
            assertEquals(List.of(4L), ids(repository.searchCustomerMetrics(
                    scope, criteria(CustomerSegment.RETURN_RISK, 0, null, 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false))));
            assertEquals(List.of(1L, 4L), ids(repository.searchCustomerMetrics(
                    scope, criteria(CustomerSegment.ACTIVE, 0, null, 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false))));

            CustomerBehaviorMetricPage activeCable = repository.searchCustomerMetrics(
                    scope, criteria(CustomerSegment.ACTIVE, 1, "cable", 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.CUSTOMER_NAME, true));
            assertEquals(List.of(4L), ids(activeCable));
            assertEquals(1, activeCable.total());
            assertEquals(List.of(4L), ids(repository.searchCustomerMetrics(
                    scope, criteria(null, 0, "0004", 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false))));
            assertTrue(repository.searchCustomerMetrics(
                    scope, criteria(null, 0, "0100", 0, 10,
                            CustomerBehaviorSearchCriteria.Sort.TOTAL_SPEND, false)).items().isEmpty());
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private CustomerBehaviorSearchCriteria criteria(
            CustomerSegment segment,
            int minimumOrders,
            String search,
            int page,
            int pageSize,
            CustomerBehaviorSearchCriteria.Sort sort,
            boolean ascending) {
        return new CustomerBehaviorSearchCriteria(
                segment, minimumOrders, search, page, pageSize, sort, ascending,
                new CustomerBehaviorConfig(
                        null, 30, 60, 90, 180, 3, 5,
                        BigDecimal.valueOf(500), BigDecimal.valueOf(0.15),
                        BigDecimal.valueOf(0.10), 3, "EGP", "Africa/Cairo"));
    }

    private List<Long> ids(CustomerBehaviorMetricPage page) {
        return page.items().stream().map(CustomerBehaviorMetricRecord::customerId).toList();
    }

    private void createFixture(JdbcTemplate jdbc, String schema, int branchId) {
        jdbc.execute("CREATE SCHEMA " + schema);
        jdbc.execute("""
                CREATE TABLE %s."Client" (
                    c_id bigint PRIMARY KEY,
                    "clientName" text,
                    "clientPhone" text,
                    "branchId" integer,
                    "registeredTime" timestamp
                )
                """.formatted(schema));
        jdbc.execute("""
                CREATE TABLE %s (
                    "orderId" bigint PRIMARY KEY,
                    "orderTime" timestamp NOT NULL,
                    "clientId" bigint,
                    "orderType" text,
                    "orderTotal" numeric,
                    "orderDiscount" numeric,
                    "orderBouncedBack" numeric
                )
                """.formatted(schema + ".\"PosOrder_" + branchId + "\""));
        jdbc.execute("""
                CREATE TABLE %s (
                    "orderDetailsId" bigserial PRIMARY KEY,
                    "orderId" bigint NOT NULL,
                    "productId" bigint,
                    "itemName" text,
                    quantity numeric,
                    total numeric,
                    "bouncedBack" integer
                )
                """.formatted(schema + ".\"PosOrderDetail_" + branchId + "\""));
        jdbc.execute("""
                CREATE TABLE %s.inventory_product (
                    product_id bigint PRIMARY KEY,
                    product_name text,
                    major text
                )
                """.formatted(schema));
        jdbc.execute("""
                CREATE TABLE %s (
                    "productId" bigint PRIMARY KEY,
                    "productName" text,
                    "major" text
                )
                """.formatted(schema + ".\"PosProduct_" + branchId + "\""));

        jdbc.update("INSERT INTO " + schema + ".\"Client\" VALUES (?, ?, ?, ?, ?)",
                1L, "Alpha", "01000000001", branchId, Timestamp.valueOf("2025-01-01 00:00:00"));
        jdbc.update("INSERT INTO " + schema + ".\"Client\" VALUES (?, ?, ?, ?, ?)",
                2L, "Beta", "01000000002", branchId, Timestamp.valueOf("2025-02-01 00:00:00"));
        jdbc.update("INSERT INTO " + schema + ".\"Client\" VALUES (?, ?, ?, ?, ?)",
                3L, "Gamma", "01000000003", branchId, Timestamp.valueOf("2026-08-10 00:00:00"));
        jdbc.update("INSERT INTO " + schema + ".\"Client\" VALUES (?, ?, ?, ?, ?)",
                4L, "Delta", "01000000004", branchId, Timestamp.valueOf("2025-03-01 00:00:00"));

        jdbc.update("INSERT INTO " + schema + ".inventory_product VALUES (1, 'Phone', 'Mobiles')");
        jdbc.update("INSERT INTO " + schema + ".inventory_product VALUES (2, 'Case', 'Accessories')");
        jdbc.update("INSERT INTO " + schema + ".inventory_product VALUES (3, 'Cable', 'Accessories')");

        long orderId = 1;
        insertOrder(jdbc, schema, branchId, orderId++, 1, "2025-01-10", 10, 0, 0, 1, 10);
        for (int day = 1; day <= 5; day++) {
            insertOrder(jdbc, schema, branchId, orderId++, 1,
                    "2026-08-" + String.format("%02d", day + 9), 200, 20, 0, 1, 200);
        }
        insertOrder(jdbc, schema, branchId, orderId++, 2, "2025-02-10", 10, 0, 0, 2, 10);
        insertOrder(jdbc, schema, branchId, orderId++, 2, "2026-05-11", 150, 0, 0, 2, 150);
        insertOrder(jdbc, schema, branchId, orderId++, 2, "2026-05-12", 150, 0, 0, 2, 150);
        insertOrder(jdbc, schema, branchId, orderId, 4, "2026-08-18", 100, 0, 20, 3, 100);
    }

    private void insertOrder(JdbcTemplate jdbc, String schema, int branchId,
                             long orderId, long customerId, String date,
                             int total, int discount, int returned,
                             long productId, int lineTotal) {
        jdbc.update("INSERT INTO " + schema + ".\"PosOrder_" + branchId
                        + "\" VALUES (?, ?, ?, 'cash', ?, ?, ?)",
                orderId, Timestamp.valueOf(date + " 12:00:00"), customerId,
                total, discount, returned);
        jdbc.update("INSERT INTO " + schema + ".\"PosOrderDetail_" + branchId
                        + "\" (\"orderId\", \"productId\", \"itemName\", quantity, total, \"bouncedBack\")"
                        + " VALUES (?, ?, '', 1, ?, 0)",
                orderId, productId, lineTotal);
    }
}
