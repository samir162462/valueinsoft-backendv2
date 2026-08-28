package com.example.valueinsoftbackend.reporting;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler;
import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler.CompiledReport;
import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler.ReportRunRequest;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.FieldRole;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.PlanMode;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportFilter;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportSource;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.SourceMode;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ViewMode;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.PlanEntitlement;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The compiler is the one place in the reporting stack that concatenates SQL,
 * so these tests exist to pin down its safety properties rather than its
 * happy path.
 *
 * <p>What must hold, forever:
 * <ul>
 *   <li>The branch scope predicate is always emitted, and always from the
 *       resolved scope rather than the request.</li>
 *   <li>Nothing a caller supplies reaches the statement as text — unknown keys
 *       are rejected, and values are bound.</li>
 *   <li>A required date range is always bounded.</li>
 * </ul>
 */
class ReportSqlCompilerTest {

    private final ReportSqlCompiler compiler = new ReportSqlCompiler();

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    // Trailing nulls are drillReportKey / drillFilterKey — no drill link in
    // these fixtures.
    private ReportField dimension(String key, String expr, boolean defaultGroup) {
        return new ReportField(key, FieldRole.DIMENSION, "label." + key, expr, "text", null, null,
                defaultGroup, false, true, true, false, null, null, 10);
    }

    private ReportField attribute(String key, String expr) {
        return new ReportField(key, FieldRole.ATTRIBUTE, "label." + key, expr, "text", null, null,
                false, false, true, false, false, null, null, 20);
    }

    private ReportField measure(String key, String expr, String aggregation) {
        return new ReportField(key, FieldRole.MEASURE, "label." + key, expr, "money", aggregation, "money",
                false, true, true, true, true, null, null, 30);
    }

    private ReportDefinition definition(List<ReportField> fields, List<ReportFilter> filters) {
        return new ReportDefinition(
                "sales.test", "pos", "reporting_core", "pos.reports.sales.view", "sales",
                "t", "d", "tabular", SourceMode.FACT, "company", PlanMode.BASIC, ViewMode.LIST,
                true, true, true, true, true, false,
                true, 400, 500, 20000, 300, null, null, 10, "active", 1,
                fields, filters,
                Map.of(SourceMode.FACT, new ReportSource(SourceMode.FACT,
                        "{{schema}}.rpt_fact_sales_line_daily f", null, "f.sale_date", "f.branch_id",
                        false, "tenant", null)));
    }

    /** A source whose NULL branch means "company level", like the general ledger. */
    private ReportDefinition glStyleDefinition() {
        List<ReportField> fields = List.of(
                dimension("account_code", "g.account_code", true),
                measure("debit_amount", "g.debit_amount", "sum"));
        return new ReportDefinition(
                "finance.test", "finance", "reporting_core", "finance.reports.statements.view", "finance",
                "t", "d", "tabular", SourceMode.LIVE, "company", PlanMode.BASIC, ViewMode.LIST,
                true, true, true, true, true, false,
                true, 400, 500, 20000, 300, null, null, 10, "active", 1,
                fields, List.of(),
                Map.of(SourceMode.LIVE, new ReportSource(SourceMode.LIVE,
                        "{{schema}}.rpt_gl_line g", null, "g.gl_date", "g.branch_id",
                        true, "tenant", null)));
    }

    /** A source over a public table keyed by company_id rather than by schema. */
    private ReportDefinition companyScopedDefinition() {
        List<ReportField> fields = List.of(
                dimension("report_key", "l.report_key", true),
                measure("runs", "l.execution_id", "count"));
        return new ReportDefinition(
                "ops.test", "reporting", "reporting_advanced", "reports.operations.view", "operations",
                "t", "d", "tabular", SourceMode.LIVE, "company", PlanMode.BASIC, ViewMode.LIST,
                true, true, true, true, true, false,
                true, 400, 500, 20000, 300, null, null, 10, "active", 1,
                fields, List.of(),
                Map.of(SourceMode.LIVE, new ReportSource(SourceMode.LIVE,
                        "public.report_execution_log l", null, "l.executed_at", null,
                        false, "company", "l.company_id")));
    }

    private ReportDefinition standardDefinition() {
        return definition(
                List.of(dimension("sale_date", "f.sale_date", true),
                        dimension("branch_id", "f.branch_id", false),
                        attribute("product_name", "MIN(f.product_name)"),
                        measure("net_amount", "f.net_amount", "sum"),
                        measure("avg_basket", "f.net_amount", "avg")),
                List.of(new ReportFilter("payment_type", "l", "select", "text",
                        "f.payment_type = :payment_type", false, null, null, 10)));
    }

    private ReportScope scope(List<Integer> branchIds) {
        return new ReportScope(42, branchIds, true, false,
                new PlanEntitlement(true, PlanMode.ADVANCED, "{}"));
    }

    private ReportRunRequest request(Map<String, Object> filters,
                                     List<String> groupBy,
                                     List<String> measures,
                                     String sortBy) {
        return new ReportRunRequest(
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31),
                List.of(), groupBy, measures, filters, sortBy, true, 100, 0, SourceMode.FACT);
    }

    // -----------------------------------------------------------------
    // Scope containment
    // -----------------------------------------------------------------

    @Test
    @DisplayName("the branch scope predicate is always emitted and bound from the resolved scope")
    void scopePredicateIsAlwaysPresent() {
        CompiledReport compiled = compiler.compile(
                standardDefinition(), request(Map.of(), null, null, null), scope(List.of(11, 22)));

        assertTrue(compiled.sql().contains("f.branch_id IN (:__scopeBranchIds)"),
                "Every compiled report must carry the scope predicate");
        assertEquals(List.of(11, 22), compiled.parameters().getValue("__scopeBranchIds"));
    }

    @Test
    @DisplayName("a branch-scoped user's predicate contains only their branch")
    void branchScopedUserCannotWiden() {
        // The request asks for three branches; the resolved scope says one.
        // The compiler binds the scope, never the request.
        ReportRunRequest wideRequest = new ReportRunRequest(
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31),
                List.of(11, 22, 33), null, null, Map.of(), null, true, 100, 0, SourceMode.FACT);

        CompiledReport compiled = compiler.compile(standardDefinition(), wideRequest, scope(List.of(22)));

        assertEquals(List.of(22), compiled.parameters().getValue("__scopeBranchIds"),
                "The compiler must bind the resolved scope, not the requested branches");
    }

    @Test
    @DisplayName("company-level rows are included for a company-wide grant")
    void nullBranchRowsAreIncludedForCompanyWideGrants() {
        ReportScope companyWide = new ReportScope(42, List.of(11, 22), true, false,
                new PlanEntitlement(true, PlanMode.ADVANCED, "{}"));

        CompiledReport compiled = compiler.compile(
                glStyleDefinition(), request(Map.of(), null, null, null), companyWide);

        // A plain IN would silently drop company-level journal lines and
        // understate every total on the trial balance.
        assertTrue(compiled.sql().contains("(g.branch_id IS NULL OR g.branch_id IN (:__scopeBranchIds))"));
    }

    @Test
    @DisplayName("company-level rows are hidden from a branch-scoped grant")
    void nullBranchRowsAreExcludedForBranchScopedGrants() {
        ReportScope branchScoped = new ReportScope(42, List.of(22), false, true,
                new PlanEntitlement(true, PlanMode.ADVANCED, "{}"));

        CompiledReport compiled = compiler.compile(
                glStyleDefinition(), request(Map.of(), null, null, null), branchScoped);

        assertFalse(compiled.sql().contains("IS NULL"),
                "A branch manager must not see company-level journal lines");
        assertTrue(compiled.sql().contains("g.branch_id IN (:__scopeBranchIds)"));
    }

    @Test
    @DisplayName("a company-keyed source is isolated by company_id, not by branch")
    void companyScopedSourceUsesCompanyPredicate() {
        CompiledReport compiled = compiler.compile(
                companyScopedDefinition(), request(Map.of(), null, null, null), scope(List.of(11, 22)));

        // Public operations tables have no tenant schema and no branch column.
        // The company predicate IS the tenant boundary here, so its absence
        // would expose every tenant's rows.
        assertTrue(compiled.sql().contains("l.company_id = :__scopeCompanyId"),
                "A company-keyed source must carry the company predicate");
        assertEquals(42, compiled.parameters().getValue("__scopeCompanyId"));

        assertFalse(compiled.sql().contains("__scopeBranchIds"),
                "A company-keyed source has no branch column to filter on");
        assertFalse(compiled.sql().contains("{{schema}}"));
        assertFalse(compiled.sql().contains("c_42."),
                "A public table must not be schema-qualified with the tenant schema");
    }

    @Test
    @DisplayName("a required date range is always bounded on both sides")
    void dateRangeIsAlwaysBounded() {
        CompiledReport compiled = compiler.compile(
                standardDefinition(), request(Map.of(), null, null, null), scope(List.of(11)));

        assertTrue(compiled.sql().contains("f.sale_date >= :__dateFrom"));
        assertTrue(compiled.sql().contains("f.sale_date <= :__dateTo"));
    }

    // -----------------------------------------------------------------
    // Injection boundary
    // -----------------------------------------------------------------

    @Test
    @DisplayName("filter values are bound, never concatenated")
    void filterValuesAreBound() {
        String hostile = "cash'; DROP TABLE public.report_definition; --";
        CompiledReport compiled = compiler.compile(
                standardDefinition(),
                request(Map.of("payment_type", hostile), null, null, null),
                scope(List.of(11)));

        assertFalse(compiled.sql().contains("DROP TABLE"),
                "A filter value must never reach the SQL text");
        assertTrue(compiled.sql().contains("f.payment_type = :payment_type"));
        assertEquals(hostile, compiled.parameters().getValue("payment_type"),
                "The value is bound as a parameter and stays inert");
    }

    @Test
    @DisplayName("an unknown filter key is rejected rather than ignored or interpolated")
    void unknownFilterIsRejected() {
        ApiException error = assertThrows(ApiException.class, () -> compiler.compile(
                standardDefinition(),
                request(Map.of("1=1; DROP TABLE x", "y"), null, null, null),
                scope(List.of(11))));
        assertEquals("REPORT_UNKNOWN_FILTER", error.getCode());
    }

    @Test
    @DisplayName("an unknown grouping key is rejected")
    void unknownGroupingIsRejected() {
        ApiException error = assertThrows(ApiException.class, () -> compiler.compile(
                standardDefinition(),
                request(Map.of(), List.of("f.branch_id; DROP TABLE x"), null, null),
                scope(List.of(11))));
        assertEquals("REPORT_UNKNOWN_FIELD", error.getCode());
    }

    @Test
    @DisplayName("an unknown or non-projected sort key is rejected")
    void sortKeyIsValidated() {
        ApiException unknown = assertThrows(ApiException.class, () -> compiler.compile(
                standardDefinition(),
                request(Map.of(), null, null, "net_amount DESC; DROP TABLE x"),
                scope(List.of(11))));
        assertEquals("REPORT_UNKNOWN_FIELD", unknown.getCode());

        ApiException notProjected = assertThrows(ApiException.class, () -> compiler.compile(
                standardDefinition(),
                request(Map.of(), List.of("sale_date"), List.of("net_amount"), "branch_id"),
                scope(List.of(11))));
        assertEquals("REPORT_SORT_NOT_PROJECTED", notProjected.getCode());
    }

    @Test
    @DisplayName("grouping by a measure is rejected")
    void cannotGroupByMeasure() {
        ApiException error = assertThrows(ApiException.class, () -> compiler.compile(
                standardDefinition(),
                request(Map.of(), List.of("net_amount"), null, null),
                scope(List.of(11))));
        assertEquals("REPORT_INVALID_GROUPING", error.getCode());
    }

    @Test
    @DisplayName("selecting a dimension as a measure is rejected")
    void cannotMeasureADimension() {
        ApiException error = assertThrows(ApiException.class, () -> compiler.compile(
                standardDefinition(),
                request(Map.of(), null, List.of("branch_id"), null),
                scope(List.of(11))));
        assertEquals("REPORT_INVALID_MEASURE", error.getCode());
    }

    // -----------------------------------------------------------------
    // Shape
    // -----------------------------------------------------------------

    @Test
    @DisplayName("the tenant schema is derived from the scope, not the request")
    void schemaComesFromScope() {
        CompiledReport compiled = compiler.compile(
                standardDefinition(), request(Map.of(), null, null, null), scope(List.of(11)));
        assertTrue(compiled.sql().contains("c_42.rpt_fact_sales_line_daily f"));
        assertFalse(compiled.sql().contains("{{schema}}"), "Every placeholder must be resolved");
    }

    @Test
    @DisplayName("attributes are projected after groups but never grouped")
    void attributesAreProjectedNotGrouped() {
        CompiledReport compiled = compiler.compile(
                standardDefinition(),
                request(Map.of(), List.of("sale_date"), List.of("net_amount"), null),
                scope(List.of(11)));

        assertTrue(compiled.sql().contains("MIN(f.product_name) AS \"product_name\""));
        // Exactly one grouping column, so the GROUP BY is ordinal 1 only. If
        // the attribute leaked into the GROUP BY this would read "1, 2".
        assertTrue(compiled.sql().contains("GROUP BY 1"));
        assertFalse(compiled.sql().contains("GROUP BY 1, 2"));
        assertEquals(List.of("sale_date", "product_name", "net_amount"),
                compiled.projection().stream().map(ReportField::fieldKey).toList());
    }

    @Test
    @DisplayName("with no measures there is no GROUP BY and attributes are dropped")
    void listModeEmitsNoGroupBy() {
        CompiledReport compiled = compiler.compile(
                standardDefinition(),
                request(Map.of(), List.of("sale_date", "branch_id"), List.of(), null),
                scope(List.of(11)));

        // measures explicitly empty -> definition defaults apply, so assert on
        // the variant that truly has none.
        ReportDefinition listOnly = definition(
                List.of(dimension("sale_date", "f.sale_date", true),
                        attribute("product_name", "MIN(f.product_name)")),
                List.of());
        CompiledReport listCompiled = compiler.compile(
                listOnly, request(Map.of(), null, null, null), scope(List.of(11)));

        assertFalse(listCompiled.sql().contains("GROUP BY"),
                "A pure document list must not be grouped");
        assertFalse(listCompiled.sql().contains("MIN(f.product_name)"),
                "An aggregate attribute is meaningless without a GROUP BY and must be dropped");
        assertTrue(compiled.sql().contains("f.sale_date"));
    }

    @Test
    @DisplayName("the row limit is clamped to the definition maximum and over-fetches by one")
    void limitIsClampedAndOverFetches() {
        ReportRunRequest greedy = new ReportRunRequest(
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31),
                List.of(), null, null, Map.of(), null, true, 999_999, 0, SourceMode.FACT);

        CompiledReport compiled = compiler.compile(standardDefinition(), greedy, scope(List.of(11)));

        assertEquals(20000, compiled.limit(), "Clamped to max_row_limit");
        assertEquals(20001, compiled.parameters().getValue("__limit"),
                "One extra row is fetched so truncation is detected rather than guessed");
    }

    @Test
    @DisplayName("a required filter with no value is rejected")
    void requiredFilterIsEnforced() {
        ReportDefinition withRequired = definition(
                List.of(dimension("sale_date", "f.sale_date", true),
                        measure("net_amount", "f.net_amount", "sum")),
                List.of(new ReportFilter("payment_type", "l", "select", "text",
                        "f.payment_type = :payment_type", true, null, null, 10)));

        ApiException error = assertThrows(ApiException.class, () -> compiler.compile(
                withRequired, request(Map.of(), null, null, null), scope(List.of(11))));
        assertEquals("REPORT_FILTER_REQUIRED", error.getCode());
    }

    @Test
    @DisplayName("a blank filter value is skipped rather than emitting an empty predicate")
    void blankFilterIsSkipped() {
        CompiledReport compiled = compiler.compile(
                standardDefinition(),
                request(Map.of("payment_type", "   "), null, null, null),
                scope(List.of(11)));
        assertFalse(compiled.sql().contains("f.payment_type = :payment_type"));
    }
}
