package com.example.valueinsoftbackend.reporting.engine;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.SourceMode;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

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
    private final NamedParameterJdbcTemplate namedJdbc;
    private final JdbcTemplate jdbcTemplate;
    private final int statementTimeoutSeconds;

    public ReportEngineService(ReportRegistry registry,
                               ReportAccessService accessService,
                               ReportSqlCompiler compiler,
                               NamedParameterJdbcTemplate namedJdbc,
                               JdbcTemplate jdbcTemplate,
                               @Value("${vls.reporting.query-timeout-seconds:20}") int statementTimeoutSeconds) {
        this.registry = registry;
        this.accessService = accessService;
        this.compiler = compiler;
        this.namedJdbc = namedJdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.statementTimeoutSeconds = Math.max(1, statementTimeoutSeconds);
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public ReportResult run(String authenticatedName, String reportKey, ReportRunCommand command) {
        long startedAt = System.currentTimeMillis();
        ReportDefinition definition = registry.require(reportKey);

        ReportScope scope = accessService.authorizeRun(
                authenticatedName, definition, command.companyId(), safeList(command.branchIds()));

        ReportSqlCompiler.ReportRunRequest request = normalize(definition, command, scope);
        ReportSqlCompiler.CompiledReport compiled = compiler.compile(definition, request, scope);

        // Bound the query at the database, not just in Java: a runaway plan
        // must not hold a connection that checkout also needs.
        jdbcTemplate.execute("SET LOCAL statement_timeout = " + (statementTimeoutSeconds * 1000));

        List<ReportField> projection = compiled.projection();
        List<Map<String, Object>> rows;
        try {
            rows = namedJdbc.query(compiled.sql(), compiled.parameters(), (rs, i) -> {
                Map<String, Object> row = new LinkedHashMap<>(projection.size());
                for (ReportField field : projection) {
                    row.put(field.fieldKey(), rs.getObject(field.fieldKey()));
                }
                return row;
            });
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
                resolveFreshness(scope.companyId(), compiled.sourceMode()));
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
        Integer planLimit = readIntLimit(scope.entitlement().limitsJson(), "max_range_days");
        if (planLimit == null || planLimit <= 0) {
            return definition.maxRangeDays();
        }
        return Math.min(definition.maxRangeDays(), planLimit);
    }

    private Integer readIntLimit(String limitsJson, String key) {
        if (limitsJson == null || limitsJson.isBlank()) {
            return null;
        }
        try {
            int idx = limitsJson.indexOf('"' + key + '"');
            if (idx < 0) {
                return null;
            }
            int colon = limitsJson.indexOf(':', idx);
            if (colon < 0) {
                return null;
            }
            int end = colon + 1;
            while (end < limitsJson.length() && (Character.isDigit(limitsJson.charAt(end))
                    || Character.isWhitespace(limitsJson.charAt(end)))) {
                end++;
            }
            String raw = limitsJson.substring(colon + 1, end).trim();
            return raw.isEmpty() ? null : Integer.parseInt(raw);
        } catch (RuntimeException e) {
            log.debug("Unparsable plan limits payload for key {}", key);
            return null;
        }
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
            Integer[] branchIds = scope.branchIds().toArray(new Integer[0]);
            jdbcTemplate.update("""
                    INSERT INTO public.report_execution_log
                        (company_id, report_key, executed_by, scope_branch_ids, scope_narrowed,
                         filter_hash, source_mode, view_mode, row_count, truncated,
                         duration_ms, cache_hit, outcome, error_code)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    scope.companyId(),
                    definition.reportKey(),
                    authenticatedName,
                    branchIds,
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
                               Instant dataFreshness) {

        public List<String> columnKeys() {
            List<String> keys = new ArrayList<>(projection.size());
            for (ReportField field : projection) {
                keys.add(field.fieldKey());
            }
            return keys;
        }
    }
}
