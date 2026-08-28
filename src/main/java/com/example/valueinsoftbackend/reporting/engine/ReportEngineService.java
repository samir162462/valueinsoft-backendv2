package com.example.valueinsoftbackend.reporting.engine;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.SourceMode;
import com.example.valueinsoftbackend.reporting.reconciliation.ReportReconciliationService;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.snapshot.ReportSnapshotService;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Executes a registered report end to end.
 *
 * <p>Order of operations is deliberate and must not be reordered:
 * <ol>
 *   <li>resolve the definition</li>
 *   <li>authorize — capability, then plan, then scope</li>
 *   <li>normalize and bound the request</li>
 *   <li>compile with the authoritative scope</li>
 *   <li>execute read-only, with a statement timeout</li>
 *   <li>shape, total, and log</li>
 * </ol>
 * Authorization happens before anything reads a row, and the scope used for
 * compilation is the one authorization returned — never the one the client
 * sent.
 */
@Service
@Slf4j
public class ReportEngineService {

    private final ReportRegistry registry;
    private final ReportAccessService accessService;
    private final ReportSqlCompiler compiler;
    private final ReportQueryExecutor queryExecutor;
    private final ReportReconciliationService reconciliationService;
    private final ReportSnapshotService snapshotService;
    private final JdbcTemplate jdbcTemplate;

    public ReportEngineService(ReportRegistry registry,
                               ReportAccessService accessService,
                               ReportSqlCompiler compiler,
                               ReportQueryExecutor queryExecutor,
                               ReportReconciliationService reconciliationService,
                               ReportSnapshotService snapshotService,
                               JdbcTemplate jdbcTemplate) {
        this.registry = registry;
        this.accessService = accessService;
        this.compiler = compiler;
        this.queryExecutor = queryExecutor;
        this.reconciliationService = reconciliationService;
        this.snapshotService = snapshotService;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Deliberately NOT {@code @Transactional}. The read owns its own read-only
     * transaction inside {@link ReportQueryExecutor}; the audit row and the
     * freshness lookup must run outside it, because a write inside a read-only
     * PostgreSQL transaction aborts that transaction and every statement after
     * it.
     */
    public ReportResult run(String authenticatedName, String reportKey, ReportRunCommand command) {
        long startedAt = System.currentTimeMillis();
        ReportDefinition definition = registry.require(reportKey);

        ReportScope scope = accessService.authorizeRun(
                authenticatedName, definition, command.companyId(), safeList(command.branchIds()));

        ReportSqlCompiler.ReportRunRequest request = normalize(definition, command, scope);
        ReportSqlCompiler.CompiledReport compiled = compiler.compile(definition, request, scope);

        // The read runs in its own read-only transaction inside
        // ReportQueryExecutor. Everything below this line — audit, freshness —
        // therefore runs on a clean, writable connection. Do not inline the
        // execution back into this method: an audit INSERT inside a read-only
        // transaction fails with 25006 and poisons the transaction, so the
        // next read returns 25P02 and a successful report becomes a 500.
        List<ReportField> projection = compiled.projection();

        // Closed fiscal periods are frozen. If this exact question has been
        // asked before over a hard-closed window, return the stored answer:
        // a statement that was printed and filed must not disagree with the
        // system a month later because a late journal landed.
        String scopeHash = snapshotService.scopeHash(scope);
        String filterHash = filterHash(request);
        boolean periodClosed = definition.requiresDateRange()
                && snapshotService.isClosedPeriod(scope.companyId(), request.dateFrom(), request.dateTo());

        if (periodClosed) {
            ReportSnapshotService.StoredSnapshot stored = snapshotService.find(
                    scope.companyId(), definition.reportKey(), definition.definitionVersion(),
                    request.dateFrom(), request.dateTo(), scopeHash, filterHash);
            if (stored != null) {
                logExecution(scope, definition, request, compiled, stored.rows().size(), false,
                        System.currentTimeMillis() - startedAt, "ok", null, authenticatedName);
                return new ReportResult(
                        definition, scope, compiled.sourceMode(), projection,
                        stored.rows(), stored.totals(), false,
                        System.currentTimeMillis() - startedAt,
                        request.dateFrom(), request.dateTo(),
                        stored.generatedAt(),
                        ReportReconciliationService.Reconciliation.notApplicable());
            }
        }

        List<Map<String, Object>> rows;
        try {
            rows = queryExecutor.execute(compiled);
        } catch (RuntimeException e) {
            logExecution(scope, definition, request, compiled, 0, false,
                    System.currentTimeMillis() - startedAt, "error", errorCode(e), authenticatedName);
            throw translate(e, reportKey);
        }

        // The compiler asked for limit+1 rows precisely so truncation is a fact
        // rather than a guess.
        boolean truncated = rows.size() > compiled.limit();
        if (truncated) {
            rows = rows.subList(0, compiled.limit());
        }

        Map<String, BigDecimal> totals = computeTotals(compiled.measures(), rows);
        Instant freshness = resolveFreshness(scope.companyId(), compiled.sourceMode());

        // Cross-check against the ledger. Runs after the read-only transaction
        // has closed, alongside the audit write, and can only ever downgrade
        // the badge — never fail the report.
        ReportReconciliationService.Reconciliation reconciliation = truncated
                // A truncated page's totals are a partial sum, so comparing
                // them to the full GL would report a variance that is an
                // artefact of paging rather than a real disagreement.
                ? ReportReconciliationService.Reconciliation.notApplicable()
                : reconciliationService.check(
                        definition.reportKey(),
                        definition.reconciliationRuleKey(),
                        scope,
                        request.dateFrom(),
                        request.dateTo(),
                        totals);

        // Freeze it, but never a partial page — a truncated result stored as
        // the permanent answer for a closed month would be worse than no
        // snapshot at all.
        if (periodClosed && !truncated) {
            snapshotService.store(
                    scope.companyId(), definition.reportKey(), definition.definitionVersion(),
                    request.dateFrom(), request.dateTo(), scopeHash, filterHash,
                    rows, totals, authenticatedName);
        }

        long elapsed = System.currentTimeMillis() - startedAt;
        logExecution(scope, definition, request, compiled, rows.size(), truncated, elapsed,
                truncated ? "truncated" : "ok", null, authenticatedName);

        return new ReportResult(
                definition,
                scope,
                compiled.sourceMode(),
                projection,
                rows,
                totals,
                truncated,
                elapsed,
                request.dateFrom(),
                request.dateTo(),
                freshness,
                reconciliation);
    }

    // -----------------------------------------------------------------
    // Request normalization
    // -----------------------------------------------------------------

    private ReportSqlCompiler.ReportRunRequest normalize(ReportDefinition definition,
                                                         ReportRunCommand command,
                                                         ReportScope scope) {
        LocalDate to = command.dateTo() != null ? command.dateTo() : LocalDate.now();
        LocalDate from = command.dateFrom() != null ? command.dateFrom() : to.minusDays(29);

        if (definition.requiresDateRange()) {
            if (from.isAfter(to)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_DATE_RANGE_INVALID",
                        "dateFrom must not be after dateTo");
            }
            long days = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1;
            int maxDays = effectiveMaxRangeDays(definition, scope);
            if (days > maxDays) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_DATE_RANGE_TOO_WIDE",
                        "This report allows at most " + maxDays + " days per run on the current plan");
            }
        }

        return new ReportSqlCompiler.ReportRunRequest(
                from,
                to,
                scope.branchIds(),
                safeList(command.groupBy()),
                safeList(command.measures()),
                command.filters() == null ? Map.of() : command.filters(),
                command.sortBy(),
                command.sortDescending(),
                command.limit(),
                command.offset(),
                command.sourceMode());
    }

    /**
     * The plan's {@code max_range_days} limit, when present, narrows the
     * definition's own ceiling. Parsed leniently: a malformed limits payload
     * must degrade to the definition default, not break every report.
     */
    private int effectiveMaxRangeDays(ReportDefinition definition, ReportScope scope) {
        Integer planLimit = scope.entitlement().intLimit("max_range_days");
        if (planLimit == null || planLimit <= 0) {
            return definition.maxRangeDays();
        }
        return Math.min(definition.maxRangeDays(), planLimit);
    }

    // -----------------------------------------------------------------
    // Shaping
    // -----------------------------------------------------------------

    private Map<String, BigDecimal> computeTotals(List<ReportField> measures, List<Map<String, Object>> rows) {
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        for (ReportField measure : measures) {
            // Only additive aggregations can be totalled by summing the page.
            // Summing a column of averages produces a number that looks right
            // and is wrong, so those are omitted rather than approximated.
            String aggregation = measure.aggregation() == null ? "" : measure.aggregation().toLowerCase();
            if (!aggregation.equals("sum") && !aggregation.equals("count")
                    && !aggregation.equals("count_distinct")) {
                continue;
            }
            BigDecimal sum = BigDecimal.ZERO;
            for (Map<String, Object> row : rows) {
                Object value = row.get(measure.fieldKey());
                if (value instanceof Number number) {
                    sum = sum.add(new BigDecimal(number.toString()));
                }
            }
            totals.put(measure.fieldKey(), sum);
        }
        return totals;
    }

    /** When was the data behind this answer last built? Null for live reads (always current). */
    private Instant resolveFreshness(int companyId, SourceMode mode) {
        if (mode != SourceMode.FACT) {
            return null;
        }
        List<java.sql.Timestamp> rows = jdbcTemplate.query("""
                SELECT MIN(last_refreshed_at) AS oldest
                  FROM public.rpt_fact_watermark
                 WHERE company_id = ? AND last_status = 'ok'
                """, (rs, i) -> rs.getTimestamp("oldest"), companyId);
        if (rows.isEmpty() || rows.get(0) == null) {
            return null;
        }
        return rows.get(0).toInstant();
    }

    // -----------------------------------------------------------------
    // Audit
    // -----------------------------------------------------------------

    private void logExecution(ReportScope scope,
                              ReportDefinition definition,
                              ReportSqlCompiler.ReportRunRequest request,
                              ReportSqlCompiler.CompiledReport compiled,
                              int rowCount,
                              boolean truncated,
                              long elapsedMs,
                              String outcome,
                              String errorCode,
                              String authenticatedName) {
        try {
            jdbcTemplate.update("""
                    INSERT INTO public.report_execution_log
                        (company_id, report_key, executed_by, scope_branch_ids, scope_narrowed,
                         filter_hash, source_mode, view_mode, row_count, truncated,
                         duration_ms, cache_hit, outcome, error_code)
                    VALUES (?, ?, ?, ?::int[], ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    scope.companyId(),
                    definition.reportKey(),
                    authenticatedName,
                    // Bound as a text literal and cast, not as Integer[]:
                    // PgJDBC cannot infer a SQL type for a Java array and
                    // throws "Can't infer the SQL type to use for an instance
                    // of [Ljava.lang.Integer;".
                    toPostgresIntArrayLiteral(scope.branchIds()),
                    scope.scopeNarrowed(),
                    filterHash(request),
                    compiled.sourceMode().dbValue(),
                    definition.defaultViewMode().name().toLowerCase(),
                    rowCount,
                    truncated,
                    (int) Math.min(elapsedMs, Integer.MAX_VALUE),
                    false,
                    outcome,
                    errorCode);
        } catch (RuntimeException e) {
            // Audit must never fail the request it is auditing.
            log.warn("Could not write report_execution_log for {}: {}", definition.reportKey(), e.getMessage());
        }
    }

    /**
     * Renders a branch list as a PostgreSQL array literal, e.g. {@code {11,22}}.
     * Values are ints resolved by the engine, never client input, so there is
     * nothing to escape.
     */
    private String toPostgresIntArrayLiteral(List<Integer> values) {
        if (values == null || values.isEmpty()) {
            return "{}";
        }
        StringBuilder literal = new StringBuilder("{");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                literal.append(',');
            }
            literal.append(values.get(i).intValue());
        }
        return literal.append('}').toString();
    }

    /**
     * Hashes the request shape, not its values. The log is queryable by support
     * staff, so raw filter values (which can carry client names or phone
     * numbers) deliberately never land in it.
     */
    private String filterHash(ReportSqlCompiler.ReportRunRequest request) {
        Map<String, Object> canonical = new TreeMap<>(request.filters());
        StringBuilder raw = new StringBuilder()
                .append(request.dateFrom()).append('|')
                .append(request.dateTo()).append('|')
                .append(request.groupBy()).append('|')
                .append(request.measures()).append('|')
                .append(request.sortBy()).append('|')
                .append(request.sortDescending()).append('|')
                .append(canonical.keySet());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : bytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(raw.toString().hashCode());
        }
    }

    // -----------------------------------------------------------------

    private ApiException translate(RuntimeException e, String reportKey) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (message.contains("canceling statement due to statement timeout")) {
            return new ApiException(HttpStatus.GATEWAY_TIMEOUT, "REPORT_TIMEOUT",
                    "The report took too long. Narrow the date range or add a filter.");
        }
        if (e instanceof ApiException apiException) {
            return apiException;
        }
        log.error("Report execution failed for {}", reportKey, e);
        return new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "REPORT_EXECUTION_FAILED",
                "The report could not be generated");
    }

    private String errorCode(RuntimeException e) {
        if (e instanceof ApiException apiException) {
            return apiException.getCode();
        }
        return e.getClass().getSimpleName();
    }

    private <T> List<T> safeList(List<T> value) {
        return value == null ? List.of() : value;
    }

    /** What a caller asks for. Everything is optional except the report key. */
    public record ReportRunCommand(Integer companyId,
                                   LocalDate dateFrom,
                                   LocalDate dateTo,
                                   List<Integer> branchIds,
                                   List<String> groupBy,
                                   List<String> measures,
                                   Map<String, Object> filters,
                                   String sortBy,
                                   boolean sortDescending,
                                   Integer limit,
                                   int offset,
                                   SourceMode sourceMode) {

        public static ReportRunCommand empty() {
            return new ReportRunCommand(null, null, null, List.of(), List.of(), List.of(),
                    new HashMap<>(), null, true, null, 0, null);
        }
    }

    /** Everything the API layer needs to build the uniform response contract. */
    public record ReportResult(ReportDefinition definition,
                               ReportScope scope,
                               SourceMode sourceMode,
                               List<ReportField> projection,
                               List<Map<String, Object>> rows,
                               Map<String, BigDecimal> totals,
                               boolean truncated,
                               long durationMs,
                               LocalDate dateFrom,
                               LocalDate dateTo,
                               Instant dataFreshness,
                               ReportReconciliationService.Reconciliation reconciliation) {

        public List<String> columnKeys() {
            List<String> keys = new ArrayList<>(projection.size());
            for (ReportField field : projection) {
                keys.add(field.fieldKey());
            }
            return keys;
        }
    }
}
