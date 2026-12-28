package com.example.valueinsoftbackend.reporting;

import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler;
import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler.CompiledReport;
import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler.ReportRunRequest;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.PlanMode;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.SourceMode;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.PlanEntitlement;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executes EVERY registered report definition against a real PostgreSQL schema.
 *
 * <h2>Why this test earns its runtime</h2>
 * Report definitions are hand-written SQL fragments in migrations. A typo in a
 * column name, a quoted identifier that should be unquoted, a join to a view
 * that does not exist for this tenant — none of it is caught by compilation,
 * by review, or by a unit test with a fabricated definition. It surfaces the
 * first time a customer opens that one report.
 *
 * <p>So this loads the real registry, runs the real compiler, and executes the
 * result. Every report, every source mode. A failure names the report key, so
 * the fix is obvious.
 *
 * <p>It executes with the row limit forced to zero: correctness of the numbers
 * is a different test's job. What this proves is that the SQL is valid against
 * the actual schema, which is the failure mode that actually happens.
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
class ReportDefinitionExecutionIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("vls_test")
            .withUsername("vls")
            .withPassword("vls");

    private static Connection connection;
    private static ReportRegistry registry;
    private static NamedParameterJdbcTemplate namedJdbc;

    private final ReportSqlCompiler compiler = new ReportSqlCompiler();

    @BeforeAll
    static void setUp() throws Exception {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate();

        connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());

        try (Statement s = connection.createStatement()) {
            ReportingTenantFixture.create(s);
        }

        // SingleConnectionDataSource with suppressClose keeps the fixture
        // schema and the queries on one connection, which keeps the test
        // simple and avoids a pool for a single-threaded suite.
        DataSource dataSource = new SingleConnectionDataSource(connection, true);

        namedJdbc = new NamedParameterJdbcTemplate(dataSource);
        registry = new ReportRegistry(new JdbcTemplate(dataSource), 0);
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (connection != null && !connection.isClosed()) {
            try (Statement s = connection.createStatement()) {
                ReportingTenantFixture.drop(s);
            }
            connection.close();
        }
    }

    @Test
    @DisplayName("the registry loads every seeded definition")
    void registryLoadsDefinitions() {
        List<ReportDefinition> definitions = registry.all();
        assertFalse(definitions.isEmpty(), "Migrations V200+ must seed report definitions");
        // A definition missing its source or fields is dropped by the registry
        // with an error log rather than surfacing as a 500. That silent drop is
        // exactly what this assertion is here to catch.
        assertTrue(definitions.size() >= 20,
                "Expected the tier-1 catalog to be loaded, found " + definitions.size());
    }

    @Test
    @DisplayName("every registered report compiles and executes against a real tenant")
    void everyReportExecutes() {
        List<ReportDefinition> definitions = registry.all();
        Map<String, String> failures = new LinkedHashMap<>();

        for (ReportDefinition definition : definitions) {
            for (SourceMode mode : definition.sources().keySet()) {
                try {
                    execute(definition, mode, companyWideScope());
                } catch (RuntimeException e) {
                    failures.put(definition.reportKey() + " [" + mode.dbValue() + "]", rootMessage(e));
                }
            }
        }

        assertTrue(failures.isEmpty(), () -> "Report definitions failed to execute:\n"
                + failures.entrySet().stream()
                        .map(entry -> "  • " + entry.getKey() + " -> " + entry.getValue())
                        .reduce("", (a, b) -> a + b + "\n"));
    }

    @Test
    @DisplayName("every report also executes for a branch-scoped reader")
    void everyReportExecutesForBranchScopedReader() {
        // A branch-scoped grant changes the emitted predicate — notably it
        // drops the "IS NULL" arm on general-ledger sources — so the branch
        // path is compiled and executed separately rather than assumed.
        List<ReportDefinition> definitions = registry.all();
        Map<String, String> failures = new LinkedHashMap<>();

        for (ReportDefinition definition : definitions) {
            for (SourceMode mode : definition.sources().keySet()) {
                try {
                    execute(definition, mode, branchScopedScope());
                } catch (RuntimeException e) {
                    failures.put(definition.reportKey() + " [" + mode.dbValue() + "]", rootMessage(e));
                }
            }
        }

        assertTrue(failures.isEmpty(), () -> "Branch-scoped execution failed:\n" + failures);
    }

    /**
     * The period-closure rule decides whether a report is frozen forever, so
     * its edge cases matter more than its happy path. The one that is easy to
     * get wrong is coverage: a window running past the end of the calendar is
     * NOT closed just because the months it does overlap are.
     */
    @Test
    @DisplayName("a window is closed only when hard-closed periods fully cover it")
    void periodClosureRequiresFullCoverage() throws Exception {
        try (Statement s = connection.createStatement()) {
            s.execute("DELETE FROM public.finance_fiscal_period WHERE company_id = "
                    + ReportingTenantFixture.COMPANY_ID);
            s.execute("DELETE FROM public.finance_fiscal_year WHERE company_id = "
                    + ReportingTenantFixture.COMPANY_ID);

            s.execute("""
                    INSERT INTO public.finance_fiscal_year
                        (fiscal_year_id, company_id, name, start_date, end_date, status)
                    VALUES ('11111111-1111-1111-1111-111111111111', %s, 'FY2026',
                            DATE '2026-01-01', DATE '2026-12-31', 'open')
                    """.formatted(ReportingTenantFixture.COMPANY_ID));

            // January hard-closed, February still open.
            s.execute("""
                    INSERT INTO public.finance_fiscal_period
                        (company_id, fiscal_year_id, period_number, name, start_date, end_date, status)
                    VALUES
                        (%s, '11111111-1111-1111-1111-111111111111', 1, 'Jan',
                         DATE '2026-01-01', DATE '2026-01-31', 'hard_closed'),
                        (%s, '11111111-1111-1111-1111-111111111111', 2, 'Feb',
                         DATE '2026-02-01', DATE '2026-02-28', 'open')
                    """.formatted(ReportingTenantFixture.COMPANY_ID, ReportingTenantFixture.COMPANY_ID));

            assertTrue(isClosed(s, "2026-01-01", "2026-01-31"),
                    "A window exactly covering a hard-closed period must be closed");

            assertFalse(isClosed(s, "2026-01-15", "2026-02-15"),
                    "Overlapping an open period must not count as closed");

            assertFalse(isClosed(s, "2025-12-01", "2026-01-31"),
                    "A window starting before the calendar is not proven closed");

            assertFalse(isClosed(s, "2026-03-01", "2026-03-31"),
                    "A window with no fiscal period at all must not count as closed");
        }
    }

    private boolean isClosed(Statement s, String from, String to) throws Exception {
        try (ResultSet rs = s.executeQuery(
                "SELECT public.rpt_period_is_closed(%s, DATE '%s', DATE '%s') AS closed"
                        .formatted(ReportingTenantFixture.COMPANY_ID, from, to))) {
            assertTrue(rs.next());
            return rs.getBoolean("closed");
        }
    }

    /**
     * Every reporting capability is granted to roles that actually exist.
     *
     * <p>This exists because V210 originally granted to a role called
     * "Manager". There is no such role — the seeded set (V7) is Owner,
     * BranchManager, Cashier, InventoryClerk, Accountant, SupportAdmin — and
     * the FK on role_grants rejected it at startup. The FK caught it, but only
     * once someone ran the application against a real database; the failure
     * mode is a backend that will not boot.
     *
     * <p>Asserting the grants landed also catches the quieter version of the
     * same mistake: a capability seeded with no grants at all, which fails no
     * constraint and simply means nobody can use the feature.
     */
    @Test
    @DisplayName("every reporting capability is granted to roles that exist")
    void reportingGrantsReferenceRealRoles() throws Exception {
        try (Statement s = connection.createStatement()) {
            try (ResultSet rs = s.executeQuery("""
                    SELECT g.role_id, g.capability_key
                      FROM public.role_grants g
                      LEFT JOIN public.role_definitions d ON d.role_id = g.role_id
                     WHERE g.capability_key LIKE 'reports.%'
                       AND d.role_id IS NULL
                    """)) {
                List<String> orphans = new ArrayList<>();
                while (rs.next()) {
                    orphans.add(rs.getString("role_id") + " -> " + rs.getString("capability_key"));
                }
                assertTrue(orphans.isEmpty(),
                        "Reporting grants reference roles that do not exist: " + orphans);
            }

            // Every reporting capability must be usable by somebody.
            try (ResultSet rs = s.executeQuery("""
                    SELECT c.capability_key
                      FROM public.platform_capabilities c
                     WHERE c.module_id = 'reporting'
                       AND c.status = 'active'
                       AND NOT EXISTS (
                            SELECT 1 FROM public.role_grants g
                             WHERE g.capability_key = c.capability_key
                               AND g.grant_mode = 'allow')
                    """)) {
                List<String> ungranted = new ArrayList<>();
                while (rs.next()) {
                    ungranted.add(rs.getString("capability_key"));
                }
                assertTrue(ungranted.isEmpty(),
                        "Reporting capabilities nobody can use: " + ungranted);
            }
        }
    }

    @Test
    @DisplayName("the narrative capability reaches the roles it was meant to")
    void narrativeCapabilityIsGranted() throws Exception {
        try (Statement s = connection.createStatement()) {
            try (ResultSet rs = s.executeQuery("""
                    SELECT role_id, scope_type
                      FROM public.role_grants
                     WHERE capability_key = 'reports.narrative.view'
                       AND grant_mode = 'allow'
                     ORDER BY role_id
                    """)) {
                Map<String, String> grants = new LinkedHashMap<>();
                while (rs.next()) {
                    grants.put(rs.getString("role_id"), rs.getString("scope_type"));
                }

                assertEquals("company", grants.get("Owner"));
                assertEquals("company", grants.get("Accountant"));
                // Branch scope, not company. A narrative must never describe
                // more than the reader is entitled to see.
                assertEquals("branch", grants.get("BranchManager"),
                        "A branch manager's narrative must stay at branch scope");
                assertFalse(grants.containsKey("Cashier"),
                        "A cashier has no report catalog access, so a narrative grant would be dead weight");
            }
        }
    }

    /**
     * A report that claims to support a narrative must be one where a narrative
     * means something. V210 clears the flag for row-level registers; this
     * asserts the intent survived, because supports_narrative defaults to TRUE
     * and a future batch of definitions will silently inherit it.
     */
    @Test
    @DisplayName("row-level registers do not offer a narrative")
    void registersDoNotSupportNarrative() throws Exception {
        List<String> registers = List.of(
                "finance.journal_register", "finance.general_ledger", "finance.account_ledger",
                "sales.order_register", "sales.line_detail", "inventory.stock_ledger",
                "ar.open_items", "client.register", "cash.shift_register");

        try (Statement s = connection.createStatement()) {
            for (String key : registers) {
                try (ResultSet rs = s.executeQuery(
                        "SELECT supports_narrative FROM public.report_definition WHERE report_key = '"
                                + key + "'")) {
                    if (!rs.next()) {
                        continue; // Not every key is seeded in every batch.
                    }
                    assertFalse(rs.getBoolean("supports_narrative"),
                            key + " lists individual records — a summary would restate the totals row");
                }
            }
        }
    }

    /**
     * The detector's value is entirely in what it does NOT flag. A detector
     * that fires on ordinary variation trains people to ignore the feed, at
     * which point the real anomaly goes unread too.
     */
    @Test
    @DisplayName("the detector flags a genuine outlier and ignores ordinary variation")
    void anomalyDetectorDistinguishesSignalFromNoise() throws Exception {
        try (Statement s = connection.createStatement()) {
            s.execute("DELETE FROM public.branch_daily_kpi WHERE company_id = "
                    + ReportingTenantFixture.COMPANY_ID);
            s.execute("DELETE FROM public.report_anomaly WHERE company_id = "
                    + ReportingTenantFixture.COMPANY_ID);

            // Ten prior Mondays around 1000, wobbling naturally, then a
            // collapse on the day under test. Mondays only, because the
            // baseline is same-weekday.
            int[] history = {1000, 1040, 980, 1010, 995, 1025, 1005, 990, 1015, 1000};
            LocalDate target = LocalDate.of(2026, 3, 30); // a Monday
            for (int i = 0; i < history.length; i++) {
                insertKpi(s, ReportingTenantFixture.BRANCH_A,
                        target.minusWeeks(history.length - (long) i), history[i]);
            }

            // Branch B: same history, and a perfectly ordinary final Monday.
            for (int i = 0; i < history.length; i++) {
                insertKpi(s, ReportingTenantFixture.BRANCH_B,
                        target.minusWeeks(history.length - (long) i), history[i]);
            }

            insertKpi(s, ReportingTenantFixture.BRANCH_A, target, 120);   // collapse
            insertKpi(s, ReportingTenantFixture.BRANCH_B, target, 1008);  // normal

            s.execute("SELECT public.rpt_detect_anomalies(%s, DATE '%s', 12, 4, 3.0)"
                    .formatted(ReportingTenantFixture.COMPANY_ID, target));

            assertEquals(1, anomalyCount(s, ReportingTenantFixture.BRANCH_A, "net_sales"),
                    "A collapse from ~1000 to 120 must be flagged");
            assertEquals(0, anomalyCount(s, ReportingTenantFixture.BRANCH_B, "net_sales"),
                    "A normal Monday must not be flagged — false alarms are what kill an anomaly feed");

            try (ResultSet rs = s.executeQuery("""
                    SELECT direction, severity, sample_size
                      FROM public.report_anomaly
                     WHERE company_id = %s AND branch_id = %s AND metric_key = 'net_sales'
                    """.formatted(ReportingTenantFixture.COMPANY_ID, ReportingTenantFixture.BRANCH_A))) {
                assertTrue(rs.next());
                assertEquals("below", rs.getString("direction"));
                assertEquals("critical", rs.getString("severity"));
                assertTrue(rs.getInt("sample_size") >= 4,
                        "The baseline must be built from enough same-weekday history to mean anything");
            }

            // Idempotent: re-running the same day updates rather than duplicates.
            s.execute("SELECT public.rpt_detect_anomalies(%s, DATE '%s', 12, 4, 3.0)"
                    .formatted(ReportingTenantFixture.COMPANY_ID, target));
            assertEquals(1, anomalyCount(s, ReportingTenantFixture.BRANCH_A, "net_sales"),
                    "Re-detection must update the existing flag, not add a second one");
        }
    }

    @Test
    @DisplayName("a day the aggregator marked incomplete is never flagged")
    void incompleteDaysAreNotAnomalies() throws Exception {
        try (Statement s = connection.createStatement()) {
            s.execute("DELETE FROM public.branch_daily_kpi WHERE company_id = "
                    + ReportingTenantFixture.COMPANY_ID);
            s.execute("DELETE FROM public.report_anomaly WHERE company_id = "
                    + ReportingTenantFixture.COMPANY_ID);

            LocalDate target = LocalDate.of(2026, 3, 30);
            for (int i = 1; i <= 10; i++) {
                insertKpi(s, ReportingTenantFixture.BRANCH_A, target.minusWeeks(i), 1000);
            }
            // A near-zero day, but flagged PARTIAL by the aggregator: the sync
            // had not finished. That is a data gap, not a business event.
            s.execute("""
                    INSERT INTO public.branch_daily_kpi
                        (company_id, branch_id, business_date, sales_amount, orders_count,
                         gross_profit_amount, data_quality_status)
                    VALUES (%s, %s, DATE '%s', 50, 1, 10, 'PARTIAL')
                    """.formatted(ReportingTenantFixture.COMPANY_ID,
                                  ReportingTenantFixture.BRANCH_A, target));

            s.execute("SELECT public.rpt_detect_anomalies(%s, DATE '%s', 12, 4, 3.0)"
                    .formatted(ReportingTenantFixture.COMPANY_ID, target));

            assertEquals(0, anomalyCount(s, ReportingTenantFixture.BRANCH_A, "net_sales"),
                    "An incomplete day must not be reported as a business anomaly");
        }
    }

    private void insertKpi(Statement s, int branchId, LocalDate day, int sales) throws Exception {
        s.execute("""
                INSERT INTO public.branch_daily_kpi
                    (company_id, branch_id, business_date, sales_amount, orders_count,
                     gross_profit_amount, data_quality_status)
                VALUES (%s, %s, DATE '%s', %s, %s, %s, 'COMPLETE')
                ON CONFLICT (company_id, branch_id, business_date) DO UPDATE
                SET sales_amount = EXCLUDED.sales_amount
                """.formatted(ReportingTenantFixture.COMPANY_ID, branchId, day,
                              sales, Math.max(1, sales / 100), sales / 4));
    }

    private int anomalyCount(Statement s, int branchId, String metric) throws Exception {
        try (ResultSet rs = s.executeQuery("""
                SELECT COUNT(*) AS n FROM public.report_anomaly
                 WHERE company_id = %s AND branch_id = %s AND metric_key = '%s'
                """.formatted(ReportingTenantFixture.COMPANY_ID, branchId, metric))) {
            assertTrue(rs.next());
            return rs.getInt("n");
        }
    }

    @Test
    @DisplayName("every drill link points at a real report and a real filter on it")
    void drillLinksResolve() {
        // The composite FK added in V203 already guarantees the filter exists
        // in the database. This asserts the same thing through the registry —
        // catching a target that loaded but was then dropped for having no
        // source or no fields, which the FK cannot see.
        Map<String, ReportDefinition> byKey = new LinkedHashMap<>();
        registry.all().forEach(definition -> byKey.put(definition.reportKey(), definition));

        Map<String, String> failures = new LinkedHashMap<>();
        for (ReportDefinition definition : registry.all()) {
            for (var field : definition.fields()) {
                if (!field.hasDrill()) {
                    continue;
                }
                String origin = definition.reportKey() + "." + field.fieldKey();
                ReportDefinition target = byKey.get(field.drillReportKey());
                if (target == null) {
                    failures.put(origin, "target report not loaded: " + field.drillReportKey());
                    continue;
                }
                if (target.filter(field.drillFilterKey()).isEmpty()) {
                    failures.put(origin, "target has no filter " + field.drillFilterKey());
                }
            }
        }

        assertTrue(failures.isEmpty(), () -> "Broken drill links:\n" + failures);
    }

    @Test
    @DisplayName("every declared filter produces valid SQL when supplied")
    void everyFilterExecutes() {
        // A filter predicate is only compiled when the caller sends a value,
        // so an unfiltered run never exercises it. This walks each filter on
        // its own with a type-appropriate probe value.
        List<ReportDefinition> definitions = registry.all();
        Map<String, String> failures = new LinkedHashMap<>();

        for (ReportDefinition definition : definitions) {
            for (var filter : definition.filters()) {
                Map<String, Object> values = Map.of(filter.filterKey(), probeValue(filter.dataType()));
                try {
                    execute(definition, definition.defaultSourceMode(), companyWideScope(), values);
                } catch (RuntimeException e) {
                    failures.put(definition.reportKey() + "." + filter.filterKey(), rootMessage(e));
                }
            }
        }

        assertTrue(failures.isEmpty(), () -> "Filter predicates failed to execute:\n" + failures);
    }

    // -----------------------------------------------------------------

    private void execute(ReportDefinition definition, SourceMode mode, ReportScope scope) {
        Map<String, Object> required = new LinkedHashMap<>();
        for (var filter : definition.filters()) {
            if (filter.required()) {
                required.put(filter.filterKey(), probeValue(filter.dataType()));
            }
        }
        execute(definition, mode, scope, required);
    }

    private void execute(ReportDefinition definition,
                         SourceMode mode,
                         ReportScope scope,
                         Map<String, Object> filters) {
        ReportRunRequest request = new ReportRunRequest(
                LocalDate.now().minusDays(30),
                LocalDate.now(),
                scope.branchIds(),
                null,
                null,
                filters,
                null,
                true,
                1,
                0,
                mode);

        CompiledReport compiled = compiler.compile(definition, request, scope);
        // queryForList rather than a callback: both RowCallbackHandler and
        // ResultSetExtractor are functional interfaces over ResultSet, so a
        // bare lambda is ambiguous. The fixture seeds no rows and the request
        // caps at one, so the result is empty either way — what is being
        // proven is that PostgreSQL accepts and plans the statement.
        namedJdbc.queryForList(compiled.sql(), compiled.parameters());
    }

    private ReportScope companyWideScope() {
        return new ReportScope(
                ReportingTenantFixture.COMPANY_ID,
                List.of(ReportingTenantFixture.BRANCH_A, ReportingTenantFixture.BRANCH_B),
                true,
                false,
                new PlanEntitlement(true, PlanMode.ADVANCED, "{}"));
    }

    private ReportScope branchScopedScope() {
        return new ReportScope(
                ReportingTenantFixture.COMPANY_ID,
                List.of(ReportingTenantFixture.BRANCH_A),
                false,
                true,
                new PlanEntitlement(true, PlanMode.ADVANCED, "{}"));
    }

    private Object probeValue(String dataType) {
        return switch (dataType) {
            case "integer" -> 1;
            case "decimal" -> java.math.BigDecimal.ONE;
            case "boolean" -> Boolean.TRUE;
            case "date" -> java.sql.Date.valueOf(LocalDate.now());
            default -> "probe";
        };
    }

    private String rootMessage(Throwable error) {
        Throwable cursor = error;
        List<String> chain = new ArrayList<>();
        while (cursor != null && chain.size() < 5) {
            if (cursor.getMessage() != null) {
                chain.add(cursor.getMessage().split("\n")[0]);
            }
            cursor = cursor.getCause();
        }
        return chain.isEmpty() ? error.toString() : chain.get(chain.size() - 1);
    }
}
