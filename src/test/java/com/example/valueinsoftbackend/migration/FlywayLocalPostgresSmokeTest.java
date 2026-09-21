package com.example.valueinsoftbackend.migration;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Docker-free migration verification for developer machines with a disposable
 * local PostgreSQL database. It is opt-in so normal test runs never touch an
 * arbitrary local database.
 */
@org.junit.jupiter.api.Tag("external-services")
@EnabledIfSystemProperty(named = "vls.local.postgres.url", matches = ".+")
class FlywayLocalPostgresSmokeTest {

    @Test
    void fullMigrationChainInstallsBranchCreationLifecycle() throws Exception {
        String url = System.getProperty("vls.local.postgres.url");
        if (!url.matches("jdbc:postgresql://[^/]+/notif_[A-Za-z0-9_-]+(?:\\?.*)?$")) {
            throw new IllegalStateException("Test database name must start with notif_; application databases are refused");
        }
        String user = System.getProperty("vls.local.postgres.user", "postgres");
        String password = System.getProperty("vls.local.postgres.password", "");

        MigrateResult result = Flyway.configure()
                .dataSource(url, user, password)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate();

        assertTrue(result.success);
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement()) {
            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT version
                    FROM public.flyway_schema_history
                    WHERE success
                    ORDER BY installed_rank DESC
                    LIMIT 1
                    """)) {
                assertTrue(resultSet.next());
                assertEquals("220", resultSet.getString(1));
            }
            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT to_regprocedure('public.provision_branch_legacy_tables(integer,integer)') IS NOT NULL,
                           to_regprocedure('public.complete_new_company_tenant_provisioning(text,integer)') IS NOT NULL,
                           to_regprocedure('public.finalize_new_company_defaults(integer)') IS NOT NULL,
                           to_regprocedure('public.ensure_standard_finance_fiscal_period(integer,date,text)') IS NOT NULL,
                           to_regprocedure('public.ensure_supplier_lifecycle_for_branch(text,integer,integer)') IS NOT NULL,
                           to_regprocedure('public.ensure_expense_foundation_for_tenant(text,integer)') IS NOT NULL,
                           EXISTS (
                               SELECT 1
                               FROM information_schema.columns
                               WHERE table_schema = 'public'
                                 AND table_name = 'Branch'
                                 AND column_name = 'creationRequestId'
                           )
                    """)) {
                assertTrue(resultSet.next());
                assertTrue(resultSet.getBoolean(1));
                assertTrue(resultSet.getBoolean(2));
                assertTrue(resultSet.getBoolean(3));
                assertTrue(resultSet.getBoolean(4));
                assertTrue(resultSet.getBoolean(5));
                assertTrue(resultSet.getBoolean(6));
                assertTrue(resultSet.getBoolean(7));
            }

            statement.execute("INSERT INTO public.\"Company\" (id, \"companyName\", currency) VALUES (990001, 'Branch Smoke Co', 'EGP')");
            UUID fiscalPeriodId;
            try (ResultSet resultSet = statement.executeQuery(
                    "SELECT public.ensure_standard_finance_fiscal_period(990001, DATE '2026-08-13', 'EGP')")) {
                assertTrue(resultSet.next());
                fiscalPeriodId = resultSet.getObject(1, UUID.class);
                assertTrue(fiscalPeriodId != null);
            }
            try (ResultSet resultSet = statement.executeQuery(
                    "SELECT public.ensure_standard_finance_fiscal_period(990001, DATE '2026-08-13', 'EGP')")) {
                assertTrue(resultSet.next());
                assertEquals(fiscalPeriodId, resultSet.getObject(1, UUID.class));
            }
            assertEquals(1, scalarCount(connection, """
                    SELECT COUNT(*)
                    FROM public.finance_fiscal_period
                    WHERE company_id = 990001
                      AND status = 'open'
                      AND start_date = DATE '2026-01-01'
                      AND end_date = DATE '2026-12-31'
                    """));
            statement.execute("CREATE SCHEMA c_990001");
            UUID requestId = UUID.fromString("82ca6ca7-8f9a-4d56-b63f-11968bef5af2");
            String branchInsert = """
                    INSERT INTO public."Branch"
                        ("branchName", "branchLocation", "branchMajor", "companyId", "creationRequestId")
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT ("companyId", "creationRequestId")
                        WHERE "creationRequestId" IS NOT NULL
                    DO UPDATE SET "creationRequestId" = EXCLUDED."creationRequestId"
                    RETURNING "branchId", (xmax = 0) AS created
                    """;
            int branchId;
            try (PreparedStatement insert = connection.prepareStatement(branchInsert)) {
                insert.setString(1, " Downtown ");
                insert.setString(2, " Cairo ");
                insert.setString(3, "Mobiles");
                insert.setInt(4, 990001);
                insert.setObject(5, requestId);
                try (ResultSet resultSet = insert.executeQuery()) {
                    assertTrue(resultSet.next());
                    branchId = resultSet.getInt("branchId");
                    assertTrue(resultSet.getBoolean("created"));
                }
                try (ResultSet resultSet = insert.executeQuery()) {
                    assertTrue(resultSet.next());
                    assertEquals(branchId, resultSet.getInt("branchId"));
                    assertFalse(resultSet.getBoolean("created"));
                }
            }

            statement.execute("SELECT public.provision_branch_legacy_tables(990001, " + branchId + ")");
            assertTrue(tableExists(connection, "c_990001", "PosOrder_" + branchId));
            assertTrue(tableExists(connection, "c_990001", "PosOrderDetail_" + branchId));
            assertTrue(tableExists(connection, "c_990001", "supplier_" + branchId));
            assertTrue(columnExists(connection, "c_990001", "PosOrder_" + branchId, "source_channel"));
            assertTrue(columnExists(connection, "c_990001", "supplier_" + branchId, "normalizedSupplierName"));

            SQLException duplicateName = assertThrows(SQLException.class, () ->
                    statement.execute("""
                            INSERT INTO public."Branch"
                                ("branchName", "branchLocation", "branchMajor", "companyId", "creationRequestId")
                            VALUES ('downtown', 'Giza', 'Mobiles', 990001, gen_random_uuid())
                            """));
            assertEquals("23505", duplicateName.getSQLState());

            long billingAccountId;
            try (ResultSet resultSet = statement.executeQuery("""
                    INSERT INTO public.billing_accounts (company_id, account_code)
                    VALUES (990001, 'branch-smoke-account')
                    RETURNING billing_account_id
                    """)) {
                assertTrue(resultSet.next());
                billingAccountId = resultSet.getLong(1);
            }
            String pendingInsert = """
                    INSERT INTO public.branch_subscriptions
                        (billing_account_id, branch_id, tenant_id, status, unit_amount)
                    VALUES (?, ?, 990001, 'pending_payment', 500)
                    """;
            try (PreparedStatement pending = connection.prepareStatement(pendingInsert)) {
                pending.setLong(1, billingAccountId);
                pending.setInt(2, branchId);
                assertEquals(1, pending.executeUpdate());
                SQLException duplicatePending = assertThrows(SQLException.class, pending::executeUpdate);
                assertEquals("23505", duplicatePending.getSQLState());
            }

            int companyId = 990002;
            statement.execute("INSERT INTO public.\"Company\" (id, \"companyName\", currency) VALUES (" + companyId + ", 'Company Provisioning Smoke', 'EGP')");
            DriverManagerDataSource dataSource = new DriverManagerDataSource(url, user, password);
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            DbBranch dbBranch = new DbBranch(jdbcTemplate);
            DbCompany dbCompany = new DbCompany(
                    jdbcTemplate,
                    new NamedParameterJdbcTemplate(jdbcTemplate),
                    dbBranch,
                    user,
                    false
            );

            assertTrue(dbCompany.createCompanySchema(companyId));
            for (String requiredTable : new String[]{
                    "hr_employee", "hr_attendance_day", "hr_leave_request",
                    "payroll_settings", "payroll_run", "payroll_run_attendance_day",
                    "pos_device", "pos_sync_batch", "pos_offline_order_import",
                    "inventory_dynamic_pricing_policy", "inventory_fx_product_impact",
                    "inventory_import_batch", "inventory_import_audit_log", "inventory_product_draft",
                    "notification_event", "loyalty_program_config",
                    "rpt_product", "rpt_fact_sales_line_daily",
                    "Expenses", "ExpensesStatic", "ExpensesStaticHistory"
            }) {
                assertTrue(tableExists(connection, "c_" + companyId, requiredTable),
                        "Missing newly provisioned tenant object " + requiredTable);
            }
            assertEquals(1, scalarCount(connection,
                    "SELECT COUNT(*) FROM c_990002.payroll_settings WHERE company_id = 990002 AND default_currency = 'EGP'"));
            assertTrue(scalarCount(connection,
                    "SELECT COUNT(*) FROM c_990002.inventory_uom_unit") >= 7);
            assertTrue(scalarCount(connection,
                    "SELECT COUNT(*) FROM c_990002.inventory_pricing_policy") >= 5);
            assertEquals(215, scalarCount(connection,
                    "SELECT foundation_version FROM public.company_tenant_schema_version WHERE company_id = 990002"));
            assertTrue(columnExists(connection, "c_" + companyId, "inventory_import_batch", "original_file_key"));

            statement.execute("""
                    INSERT INTO public.users (id, "userName", "userPassword", "userEmail", "userRole")
                    VALUES (990002, 'company-provisioning-owner', 'test-only', 'company-provisioning@example.test', 'Owner')
                    """);
            statement.execute("""
                    INSERT INTO public.tenants
                        (tenant_id, package_id, template_id, business_package_id, status, config_version, legacy_plan_name, bootstrap_source)
                    VALUES (990002, 'business', 'single_branch_retail', 'mobile_shop', 'onboarding', 'v1', 'business', 'api')
                    """);
            statement.execute("""
                    INSERT INTO public.onboarding_states
                        (tenant_id, status, current_step, completed_steps, required_next_action, diagnostics)
                    VALUES (990002, 'in_progress', 'branch_setup', '["company_created"]', 'create_first_branch', '{}')
                    """);
            statement.execute("""
                    INSERT INTO public.tenant_role_assignments
                        (tenant_id, user_id, role_id, status, assigned_by_user_id, source, scope_type, scope_branch_id)
                    VALUES (990002, 990002, 'Owner', 'active', 990002, 'bootstrap', 'company', NULL)
                    """);

            int provisioningBranchId = dbBranch.createBranchWithTables(
                    "Provisioning Branch",
                    "Cairo",
                    "Mobiles",
                    companyId,
                    UUID.fromString("e4e95d45-1553-4cf4-b782-f403310645c1")
            ).branchId();
            statement.execute("""
                    INSERT INTO public.finance_account
                        (company_id, account_code, account_name, account_type, normal_balance, account_path,
                         account_level, is_postable, is_system, status, currency_code)
                    VALUES
                        (990002, '1011', 'Cash',                'asset',     'debit',  '/1011', 0, TRUE, TRUE, 'active', 'EGP'),
                        (990002, '2100', 'Deductions Payable',  'liability', 'credit', '/2100', 0, TRUE, TRUE, 'active', 'EGP'),
                        (990002, '2500', 'Salary Payable',      'liability', 'credit', '/2500', 0, TRUE, TRUE, 'active', 'EGP'),
                        (990002, '4000', 'Sales Revenue',       'revenue',   'credit', '/4000', 0, TRUE, TRUE, 'active', 'EGP'),
                        (990002, '6200', 'Salary Expense',      'expense',   'debit',  '/6200', 0, TRUE, TRUE, 'active', 'EGP')
                    """);
            String financeMappingInsert = """
                    INSERT INTO public.finance_account_mapping
                        (company_id, branch_id, mapping_key, account_id, priority, effective_from, status)
                    SELECT ?, ?, 'pos.sales', account_id, 100, CURRENT_DATE, 'active'
                    FROM public.finance_account
                    WHERE company_id = ? AND account_code = '4000'
                    """;
            try (PreparedStatement mapping = connection.prepareStatement(financeMappingInsert)) {
                mapping.setInt(1, companyId);
                mapping.setInt(2, provisioningBranchId);
                mapping.setInt(3, companyId);
                assertEquals(1, mapping.executeUpdate());
            }

            assertTrue(dbCompany.finalizeCompanyProvisioning(companyId));
            assertTrue(tableExists(connection, "c_" + companyId, "PosOrder_" + provisioningBranchId));
            assertEquals(1, scalarCount(connection,
                    "SELECT COUNT(*) FROM c_990002.hr_shift "
                            + "WHERE company_id = 990002 AND branch_id = "
                            + provisioningBranchId
                            + " AND is_active"));
            assertEquals(1, scalarCount(connection, """
                    SELECT COUNT(*)
                    FROM c_990002.payroll_settings
                    WHERE company_id = 990002
                      AND default_currency = 'EGP'
                      AND salary_expense_account_id IS NOT NULL
                      AND salary_payable_account_id IS NOT NULL
                      AND cash_bank_account_id IS NOT NULL
                      AND deduction_payable_account_id IS NOT NULL
                    """));
            assertEquals(1, scalarCount(connection, """
                    SELECT COUNT(*)
                    FROM public.company_tenant_schema_version
                    WHERE company_id = 990002 AND foundation_version = 215 AND finalized_at IS NOT NULL
                    """));
        }
    }

    private int scalarCount(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            assertTrue(resultSet.next());
            return resultSet.getInt(1);
        }
    }

    private boolean tableExists(Connection connection, String schema, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.tables
                    WHERE table_schema = ? AND table_name = ?
                )
                """)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() && resultSet.getBoolean(1);
            }
        }
    }

    private boolean columnExists(Connection connection, String schema, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.columns
                    WHERE table_schema = ? AND table_name = ? AND column_name = ?
                )
                """)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            statement.setString(3, column);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() && resultSet.getBoolean(1);
            }
        }
    }
}
