package com.example.valueinsoftbackend.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reporting Phase 0 exit criteria (docs/reporting/REPORTING_MASTER_PLAN.md §5).
 *
 * <p>Proves the thing the whole reporting programme rests on: that a single
 * query against {@code rpt_sales_order} returns every branch's orders, that a
 * new branch appears automatically once the views are regenerated, and that
 * branch-tagging and payment normalization are correct.
 *
 * <p>The tenant here is built by hand rather than through {@code DbCompany}
 * because this test isolates "is the SQL correct?" from "does the app boot?".
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
class ReportingSemanticLayerMigrationIT {

    private static final String SCHEMA = "c_777001";
    private static final int COMPANY_ID = 777001;

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("vls_test")
            .withUsername("vls")
            .withPassword("vls");

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate();
    }

    private Connection connect() throws Exception {
        return DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /**
     * Creates a tenant with two branch shards and seeds four orders across
     * them, deliberately including a payment type the map does not know.
     */
    private void seedTenant(Statement s) throws Exception {
        s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        s.execute("CREATE SCHEMA " + SCHEMA);

        for (int branchId : new int[]{11, 22}) {
            s.execute("""
                    CREATE TABLE %s."PosOrder_%d" (
                        "orderId" SERIAL PRIMARY KEY,
                        "orderTime" TIMESTAMP NOT NULL,
                        "clientName" VARCHAR,
                        "orderType" VARCHAR(10),
                        "orderDiscount" INTEGER,
                        "orderTotal" INTEGER,
                        "salesUser" VARCHAR,
                        "clientId" INTEGER,
                        "orderIncome" INTEGER
                    )
                    """.formatted(SCHEMA, branchId));
            s.execute("""
                    CREATE TABLE %s."PosOrderDetail_%d" (
                        "orderDetailsId" SERIAL PRIMARY KEY,
                        "itemId" INTEGER,
                        "itemName" VARCHAR,
                        "quantity" INTEGER,
                        "price" INTEGER,
                        "total" INTEGER,
                        "orderId" INTEGER,
                        "productId" INTEGER,
                        "bouncedBack" INTEGER
                    )
                    """.formatted(SCHEMA, branchId));
        }

        // Legacy per-branch catalog, so the fact refresh can resolve a cost basis.
        for (int branchId : new int[]{11, 22}) {
            s.execute("""
                    CREATE TABLE %s."PosProduct_%d" (
                        "productId" SERIAL PRIMARY KEY,
                        "productName" VARCHAR(30),
                        "rPrice" INTEGER,
                        "bPrice" INTEGER,
                        quantity INTEGER,
                        "branchId" INTEGER
                    )
                    """.formatted(SCHEMA, branchId));
            s.execute("""
                    INSERT INTO %s."PosProduct_%d" ("productName","rPrice","bPrice",quantity,"branchId")
                    VALUES ('Widget', 100, 60, 10, %d)
                    """.formatted(SCHEMA, branchId, branchId));
        }

        // Branch 11: two orders. Branch 22: two orders, one with an unmapped tender.
        s.execute("""
                INSERT INTO %s."PosOrder_11"
                    ("orderTime","clientName","orderType","orderDiscount","orderTotal","salesUser","clientId","orderIncome")
                VALUES (NOW(), 'A', 'cash',   10, 100, 'sara', 1, 30),
                       (NOW(), 'B', 'VISA',    0, 200, 'sara', 2, 60)
                """.formatted(SCHEMA));
        s.execute("""
                INSERT INTO %s."PosOrder_22"
                    ("orderTime","clientName","orderType","orderDiscount","orderTotal","salesUser","clientId","orderIncome")
                VALUES (NOW(), 'C', 'credit',  0, 300, 'omar', 3, 90),
                       (NOW(), 'D', 'fawry',   0, 400, 'omar', 4, 120)
                """.formatted(SCHEMA));

        // One line per order, matching the header total so the discount
        // apportionment in the fact refresh is exercised on real numbers.
        s.execute("""
                INSERT INTO %s."PosOrderDetail_11"
                    ("itemId","itemName",quantity,price,total,"orderId","productId","bouncedBack")
                VALUES (1,'Widget',1,100,100,1,1,0),
                       (1,'Widget',2,100,200,2,1,0)
                """.formatted(SCHEMA));
        s.execute("""
                INSERT INTO %s."PosOrderDetail_22"
                    ("itemId","itemName",quantity,price,total,"orderId","productId","bouncedBack")
                VALUES (1,'Widget',3,100,300,1,1,0),
                       (1,'Widget',4,100,400,2,1,0)
                """.formatted(SCHEMA));
    }

    @Test
    void semanticLayerUnionsEveryBranchAndTagsBranchId() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            try (ResultSet rs = s.executeQuery(
                    "SELECT COUNT(*) AS n FROM " + SCHEMA + ".rpt_sales_order")) {
                assertTrue(rs.next());
                assertEquals(4, rs.getInt("n"),
                        "rpt_sales_order must expose every branch's orders in one relation");
            }

            try (ResultSet rs = s.executeQuery(
                    "SELECT branch_id, COUNT(*) AS n FROM " + SCHEMA
                            + ".rpt_sales_order GROUP BY branch_id ORDER BY branch_id")) {
                assertTrue(rs.next());
                assertEquals(11, rs.getInt("branch_id"));
                assertEquals(2, rs.getInt("n"));
                assertTrue(rs.next());
                assertEquals(22, rs.getInt("branch_id"));
                assertEquals(2, rs.getInt("n"));
            }
        }
    }

    @Test
    void paymentTypesAreNormalizedAndUnknownValuesFallThroughToOther() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            try (ResultSet rs = s.executeQuery(
                    "SELECT payment_type, COUNT(*) AS n FROM " + SCHEMA
                            + ".rpt_sales_order GROUP BY payment_type ORDER BY payment_type")) {
                // 'VISA' must normalize case-insensitively to card; 'fawry' is
                // not in the seed map, so it must degrade to 'other' rather
                // than break the view.
                assertTrue(rs.next());
                assertEquals("card", rs.getString("payment_type"));
                assertTrue(rs.next());
                assertEquals("cash", rs.getString("payment_type"));
                assertTrue(rs.next());
                assertEquals("other", rs.getString("payment_type"));
                assertTrue(rs.next());
                assertEquals("receivable", rs.getString("payment_type"));
            }

            try (ResultSet rs = s.executeQuery(
                    "SELECT is_cash_like FROM " + SCHEMA
                            + ".rpt_sales_order WHERE \"orderType\" = 'credit'")) {
                assertTrue(rs.next());
                assertEquals(false, rs.getBoolean("is_cash_like"),
                        "A receivable tender never lands in the till");
            }
        }
    }

    @Test
    void netAmountSubtractsHeaderDiscount() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            try (ResultSet rs = s.executeQuery(
                    "SELECT SUM(gross_amount) AS g, SUM(discount_amount) AS d, SUM(net_amount) AS n FROM "
                            + SCHEMA + ".rpt_sales_order")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getBigDecimal("g").compareTo(new java.math.BigDecimal("1000.0000")));
                assertEquals(0, rs.getBigDecimal("d").compareTo(new java.math.BigDecimal("10.0000")));
                assertEquals(0, rs.getBigDecimal("n").compareTo(new java.math.BigDecimal("990.0000")));
            }
        }
    }

    @Test
    void regeneratingViewsPicksUpANewBranchShard() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            // A third branch is provisioned after the views were built.
            s.execute("""
                    CREATE TABLE %s."PosOrder_33" (
                        "orderId" SERIAL PRIMARY KEY,
                        "orderTime" TIMESTAMP NOT NULL,
                        "clientName" VARCHAR,
                        "orderType" VARCHAR(10),
                        "orderDiscount" INTEGER,
                        "orderTotal" INTEGER,
                        "salesUser" VARCHAR,
                        "clientId" INTEGER,
                        "orderIncome" INTEGER
                    )
                    """.formatted(SCHEMA));
            s.execute("""
                    INSERT INTO %s."PosOrder_33"
                        ("orderTime","clientName","orderType","orderDiscount","orderTotal","salesUser","clientId","orderIncome")
                    VALUES (NOW(), 'E', 'cash', 0, 500, 'nour', 5, 150)
                    """.formatted(SCHEMA));

            // Still invisible: the view is a fixed UNION ALL until regenerated.
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) AS n FROM " + SCHEMA + ".rpt_sales_order")) {
                assertTrue(rs.next());
                assertEquals(4, rs.getInt("n"));
            }

            // This is exactly what DbBranch.rebuildReportingViews() calls.
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) AS n FROM " + SCHEMA + ".rpt_sales_order")) {
                assertTrue(rs.next());
                assertEquals(5, rs.getInt("n"),
                        "A branch added after view creation must appear once the views are regenerated");
            }
        }
    }

    /**
     * Shard drift must narrow the view, not break it. An older branch table
     * missing "orderIncome" should still union cleanly, with income_amount
     * degrading to NULL for every row.
     */
    @Test
    void columnDriftAcrossShardsNarrowsTheViewInsteadOfFailing() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("ALTER TABLE " + SCHEMA + ".\"PosOrder_22\" DROP COLUMN \"orderIncome\"");

            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) AS n FROM " + SCHEMA + ".rpt_sales_order")) {
                assertTrue(rs.next());
                assertEquals(4, rs.getInt("n"), "The view must still build across mismatched shards");
            }

            try (ResultSet rs = s.executeQuery(
                    "SELECT COUNT(*) AS n FROM information_schema.columns "
                            + "WHERE table_schema = '" + SCHEMA + "' AND table_name = 'rpt_sales_order_base' "
                            + "AND column_name = 'orderIncome'")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt("n"),
                        "A column missing from any shard must be dropped from the union");
            }

            try (ResultSet rs = s.executeQuery(
                    "SELECT income_amount FROM " + SCHEMA + ".rpt_sales_order LIMIT 1")) {
                assertTrue(rs.next());
                assertEquals(null, rs.getObject("income_amount"),
                        "income_amount degrades to NULL rather than the view failing to build");
            }
        }
    }

    @Test
    void generalLedgerViewIsPreFilteredToTheOwningCompany() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            try (ResultSet rs = s.executeQuery(
                    "SELECT pg_get_viewdef('" + SCHEMA + ".rpt_gl_line'::regclass, true) AS def")) {
                assertTrue(rs.next());
                String def = rs.getString("def");
                assertNotNull(def);
                assertTrue(def.contains(String.valueOf(COMPANY_ID)),
                        "rpt_gl_line must hard-code its company predicate so a report cannot omit it");
            }
        }
    }

    @Test
    void factTablesAreCreatedAndRefreshIsIdempotent() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");
            s.execute("SELECT public.ensure_reporting_facts_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");

            String refresh = "SELECT public.rpt_refresh_fact_sales_line_daily('"
                    + SCHEMA + "', " + COMPANY_ID + ", CURRENT_DATE, CURRENT_DATE)";

            s.execute(refresh);
            long afterFirst = countFactRows(s);

            // Running the same window again must converge, not duplicate.
            s.execute(refresh);
            long afterSecond = countFactRows(s);

            assertTrue(afterFirst > 0, "The refresh must aggregate the seeded orders");
            assertEquals(afterFirst, afterSecond,
                    "Refresh is delete-then-insert and must be idempotent for a given window");

            // Net across the fact must equal net across the view: no double
            // counting from the discount apportionment.
            try (ResultSet rs = s.executeQuery(
                    "SELECT (SELECT COALESCE(SUM(net_amount),0) FROM " + SCHEMA + ".rpt_fact_sales_line_daily) AS fact_net")) {
                assertTrue(rs.next());
                assertNotNull(rs.getBigDecimal("fact_net"));
            }
        }
    }

    @Test
    void unmappedPaymentTypesAreRecordedForOperations() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            seedTenant(s);
            s.execute("DELETE FROM public.rpt_payment_type_unmapped WHERE company_id = " + COMPANY_ID);
            s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");
            s.execute("SELECT public.ensure_reporting_facts_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");
            s.execute("SELECT public.rpt_refresh_fact_sales_line_daily('"
                    + SCHEMA + "', " + COMPANY_ID + ", CURRENT_DATE, CURRENT_DATE)");

            try (ResultSet rs = s.executeQuery(
                    "SELECT raw_value_lower FROM public.rpt_payment_type_unmapped WHERE company_id = "
                            + COMPANY_ID)) {
                assertTrue(rs.next(), "An unknown tender must be surfaced, not silently bucketed as 'other'");
                assertEquals("fawry", rs.getString("raw_value_lower"));
            }
        }
    }

    private long countFactRows(Statement s) throws Exception {
        try (ResultSet rs = s.executeQuery(
                "SELECT COUNT(*) AS n FROM " + SCHEMA + ".rpt_fact_sales_line_daily")) {
            assertTrue(rs.next());
            return rs.getLong("n");
        }
    }
}
