package com.example.valueinsoftbackend.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1-9 keystone test (also validates P1-8): boots a real PostgreSQL, runs the FULL Flyway
 * migration set (V0 baseline -> V1 -> ... -> latest) against an empty database, and asserts
 * the schema is built end to end. This is the test that proves a fresh Postgres can be built
 * by Flyway alone — the thing that was impossible before the V0 legacy baseline.
 *
 * <p>Runs only where a Docker runtime is available (CI / local Docker). Uses the pgvector
 * image so the AI knowledge migration (V98) works whether or not it enables the vector
 * extension, and because the base image ships the contrib modules (pgcrypto) used by V50.</p>
 *
 * <p>No Spring context is started here on purpose — this isolates "do the migrations apply?"
 * from "does the whole app boot?" (secrets, AI, S3). Spring-context Postgres tests extend
 * {@code AbstractPostgresIntegrationTest}.</p>
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
class FlywayMigrationSmokeTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("vls_test")
            .withUsername("vls")
            .withPassword("vls");

    private static MigrateResult initialMigration;

    @org.junit.jupiter.api.BeforeAll
    static void migrateEmptyDatabase() {
        Flyway flyway = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load();

        initialMigration = flyway.migrate();
    }

    @Test
    void flywayBuildsCompleteSchemaFromScratch() throws Exception {
        MigrateResult result = initialMigration;

        assertTrue(result.success, "Flyway migration must succeed on a fresh PostgreSQL");
        assertTrue(result.migrationsExecuted > 0, "At least the baseline + migrations should run");

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {

            // Legacy base (created by the V0 baseline).
            assertTableExists(connection, "Company");
            assertTableExists(connection, "Branch");
            assertTableExists(connection, "users");
            assertTableExists(connection, "PosProduct");
            assertTableExists(connection, "SupplierBProduct");
            assertTableExists(connection, "supplier "); // trailing space is intentional

            // Modern tables (created by later migrations) prove the chain ran on top of V0.
            assertTableExists(connection, "finance_journal_entry");
            assertTableExists(connection, "billing_invoices");
            assertTableExists(connection, "inventory_product");
            assertTableExists(connection, "platform_capabilities");
            assertTableExists(connection, "inventory_tenant_schema_version");
            assertOnboardingStatusAllowed(connection, "awaiting_payment");
            assertOnboardingStatusAllowed(connection, "completed");
            assertFunctionExists(connection, "ensure_inventory_workspace_receipt_foundation_for_tenant");
            assertFunctionExists(connection, "inventory_tenant_schema_drift");
            assertFunctionExists(connection, "ensure_standard_finance_fiscal_period");
            assertFunctionExists(connection, "ensure_supplier_lifecycle_for_branch");
            assertFunctionExists(connection, "ensure_expense_foundation_for_tenant");

            // Reporting Phase 0 (V193-V197): loyalty under Flyway, drift
            // detection, payment normalization, semantic layer, fact tables.
            assertFunctionExists(connection, "ensure_loyalty_for_tenant");
            assertTableExists(connection, "rpt_tenant_expected_object");
            assertFunctionExists(connection, "rpt_tenant_schema_drift");
            assertFunctionExists(connection, "rpt_tenant_schema_drift_all");
            assertTableExists(connection, "rpt_payment_type_map");
            assertTableExists(connection, "rpt_payment_type_unmapped");
            assertFunctionExists(connection, "rpt_canonical_payment_type");
            assertFunctionExists(connection, "rpt_build_branch_union_view");
            assertFunctionExists(connection, "rpt_passthrough_view");
            assertFunctionExists(connection, "ensure_reporting_views_for_tenant");
            assertTableExists(connection, "rpt_fact_watermark");
            assertFunctionExists(connection, "ensure_reporting_facts_for_tenant");
            assertFunctionExists(connection, "rpt_refresh_all_facts_for_tenant");

            // Reporting Phase 1 (V198-V200): registry, entitlements, first definitions.
            assertTableExists(connection, "report_definition");
            assertTableExists(connection, "report_definition_field");
            assertTableExists(connection, "report_definition_filter");
            assertTableExists(connection, "report_definition_source");
            assertTableExists(connection, "report_saved_view");
            assertTableExists(connection, "report_execution_log");

            // Transient legacy table was created (V0) and then dropped (V119).
            assertTableAbsent(connection, "CompanySubscription");

            // P1-7 immutability trigger was installed by V139.
            assertTriggerExists(connection, "trg_finance_journal_entry_immutable");
        }
    }

    @Test
    void reportingAgingViewsUseCalendarDaysForTimestampDueDates() throws Exception {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate();

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS c_999998 CASCADE");
            statement.execute("CREATE SCHEMA c_999998");
            statement.execute("""
                    CREATE TABLE c_999998.ar_open_item (
                        open_item_id BIGINT PRIMARY KEY,
                        due_date TIMESTAMP
                    )
                    """);
            statement.execute("""
                    CREATE TABLE c_999998.ap_open_item (
                        open_item_id BIGINT PRIMARY KEY,
                        due_date TIMESTAMP
                    )
                    """);
            statement.execute("""
                    INSERT INTO c_999998.ar_open_item (open_item_id, due_date)
                    VALUES
                        (1, CURRENT_DATE),
                        (2, CURRENT_DATE - INTERVAL '31 days'),
                        (3, CURRENT_DATE + INTERVAL '5 days'),
                        (4, NULL)
                    """);
            statement.execute("""
                    INSERT INTO c_999998.ap_open_item (open_item_id, due_date)
                    VALUES (1, CURRENT_DATE - INTERVAL '91 days')
                    """);

            statement.execute("SELECT public.ensure_reporting_views_for_tenant('c_999998', 999998)");

            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT open_item_id, days_overdue, aging_bucket
                    FROM c_999998.rpt_ar_open_item
                    ORDER BY open_item_id
                    """)) {
                assertTrue(resultSet.next());
                assertEquals(0, resultSet.getInt("days_overdue"));
                assertEquals("current", resultSet.getString("aging_bucket"));

                assertTrue(resultSet.next());
                assertEquals(31, resultSet.getInt("days_overdue"));
                assertEquals("31-60", resultSet.getString("aging_bucket"));

                assertTrue(resultSet.next());
                assertEquals(0, resultSet.getInt("days_overdue"));
                assertEquals("current", resultSet.getString("aging_bucket"));

                assertTrue(resultSet.next());
                assertEquals(0, resultSet.getInt("days_overdue"));
                assertEquals("unknown", resultSet.getString("aging_bucket"));
                assertFalse(resultSet.next());
            }

            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT days_overdue, aging_bucket
                    FROM c_999998.rpt_ap_open_item
                    WHERE open_item_id = 1
                    """)) {
                assertTrue(resultSet.next());
                assertEquals(91, resultSet.getInt("days_overdue"));
                assertEquals("90+", resultSet.getString("aging_bucket"));
            }
        }
    }

    @Test
    void serializedUnitCostBackfillToleratesInvalidLegacyImeiRows() throws Exception {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate();

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS c_999999 CASCADE");
            statement.execute("CREATE SCHEMA c_999999");
            statement.execute("""
                    CREATE TABLE c_999999.inventory_product_unit (
                        product_unit_id BIGSERIAL PRIMARY KEY,
                        product_id BIGINT NOT NULL,
                        branch_id BIGINT NOT NULL,
                        tracking_type TEXT NOT NULL,
                        unit_identifier TEXT NOT NULL,
                        imei TEXT,
                        serial_number TEXT,
                        purchase_reference_type TEXT,
                        purchase_reference_id TEXT
                    )
                    """);
            statement.execute("""
                    CREATE TABLE c_999999.\"InventoryTransactions_1080\" (
                        \"transId\" BIGINT PRIMARY KEY,
                        \"transTotal\" NUMERIC(19,4) NOT NULL,
                        \"NumItems\" INTEGER NOT NULL
                    )
                    """);
            statement.execute("""
                    INSERT INTO c_999999.inventory_product_unit (
                        product_id, branch_id, tracking_type, unit_identifier, imei,
                        purchase_reference_type, purchase_reference_id
                    ) VALUES (
                        1, 1080, 'IMEI', '12345678911111', '12345678911111',
                        'INVENTORY_TRANSACTION', '1'
                    )
                    """);
            statement.execute("""
                    INSERT INTO c_999999.\"InventoryTransactions_1080\"
                        (\"transId\", \"transTotal\", \"NumItems\")
                    VALUES (1, 90000, 1)
                    """);
            statement.execute("SELECT public.ensure_serialized_inventory_imei_constraints_for_tenant('c_999999')");

            statement.execute("SELECT public.ensure_serialized_inventory_unit_costing_for_tenant('c_999999')");

            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT acquisition_cost
                    FROM c_999999.inventory_product_unit
                    WHERE product_unit_id = 1
                    """)) {
                assertTrue(resultSet.next());
                assertEquals("90000.0000", resultSet.getBigDecimal("acquisition_cost").toPlainString());
            }

            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT convalidated
                    FROM pg_constraint
                    WHERE conrelid = 'c_999999.inventory_product_unit'::regclass
                      AND conname = 'inventory_product_unit_imei_luhn_ck'
                    """)) {
                assertTrue(resultSet.next(), "The IMEI constraint must be restored after the cost backfill");
                assertFalse(resultSet.getBoolean("convalidated"),
                        "Historical invalid IMEIs must remain tolerated while new writes are checked");
            }
        }
    }

    private void assertTableExists(Connection connection, String tableName) throws Exception {
        assertTrue(tableExists(connection, tableName),
                "Expected public.\"" + tableName + "\" to exist after migration");
    }

    private void assertTableAbsent(Connection connection, String tableName) throws Exception {
        assertTrue(!tableExists(connection, tableName),
                "Expected public.\"" + tableName + "\" to be absent (dropped by a later migration)");
    }

    private boolean tableExists(Connection connection, String tableName) throws Exception {
        String sql = "SELECT 1 FROM information_schema.tables "
                + "WHERE table_schema = 'public' AND table_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tableName);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private void assertTriggerExists(Connection connection, String triggerName) throws Exception {
        String sql = "SELECT 1 FROM pg_trigger WHERE tgname = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, triggerName);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertNotNull(resultSet);
                assertTrue(resultSet.next(), "Expected trigger " + triggerName + " to exist (V139)");
            }
        }
    }

    private void assertFunctionExists(Connection connection, String functionName) throws Exception {
        String sql = "SELECT 1 FROM pg_proc WHERE proname = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, functionName);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next(), "Expected function " + functionName + " to exist");
            }
        }
    }

    private void assertOnboardingStatusAllowed(Connection connection, String status) throws Exception {
        String sql = "SELECT pg_get_constraintdef(oid) FROM pg_constraint "
                + "WHERE conrelid = 'public.onboarding_states'::regclass "
                + "AND conname = 'chk_onboarding_states_status'";
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            assertTrue(resultSet.next(), "Expected onboarding status constraint to exist");
            assertTrue(resultSet.getString(1).contains("'" + status + "'"),
                    "Expected onboarding status constraint to permit " + status);
        }
    }
}
