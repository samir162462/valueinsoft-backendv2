package com.example.valueinsoftbackend.reporting.engine;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.FieldRole;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportFilter;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportSource;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.SourceMode;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns a definition plus a request into one parameterized SQL statement.
 *
 * <h2>The injection boundary</h2>
 * This class concatenates strings into SQL, so the rule it enforces is worth
 * stating precisely:
 *
 * <ul>
 *   <li>Everything interpolated as <em>text</em> — the FROM clause, column
 *       expressions, filter predicates, the tenant schema — originates in the
 *       Flyway-owned registry or in {@link TenantSqlIdentifiers}. None of it can
 *       be influenced by a request.</li>
 *   <li>Everything originating in a request — filter values, dates, the branch
 *       list, limit and offset — is bound as a named JDBC parameter.</li>
 *   <li>Request-supplied field and filter <em>keys</em> are not interpolated
 *       either; they are looked up in the definition, and an unknown key is
 *       rejected. The key never reaches the statement, only the definition's
 *       own expression does.</li>
 * </ul>
 *
 * <p>{@code ReportEngineSecurityTest} asserts these properties directly, and
 * the Phase 1 scope-containment suite runs every registered report as every
 * role to prove the branch predicate cannot be escaped.
 */
@Component
public class ReportSqlCompiler {

    private static final String SCHEMA_TOKEN = "{{schema}}";

    /**
     * @param request  validated request
     * @param scope    authoritative scope — its branch list is injected as a
     *                 predicate regardless of anything the request said
     */
    public CompiledReport compile(ReportDefinition definition,
                                  ReportRunRequest request,
                                  ReportScope scope) {

        SourceMode mode = request.sourceMode() != null ? request.sourceMode() : definition.defaultSourceMode();
        ReportSource source = definition.resolveSource(mode);

        String schema = TenantSqlIdentifiers.companySchema(scope.companyId());
        // Belt and braces: companySchema already builds "c_<positive int>", but
        // the value is about to be interpolated, so validate the shape too.
        TenantSqlIdentifiers.requireIdentifier(schema, "tenantSchema");

        List<ReportField> groups = resolveGroups(definition, request);
        List<ReportField> measures = resolveMeasures(definition, request);

        if (groups.isEmpty() && measures.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_NO_COLUMNS",
                    "Select at least one grouping or measure");
        }

        // ATTRIBUTES: descriptive columns that ride along with a grouping
        // without changing its grain — a product name next to a product id, a
        // client name next to a client id. Their expression is always an
        // aggregate (MIN(...)), so they are projected but never added to the
        // GROUP BY. They only make sense in an aggregated query: with no
        // measures there is no GROUP BY, and MIN() over an ungrouped select
        // would collapse the whole result to one row. So they are dropped in
        // list mode, where the dimension itself is already projected verbatim.
        List<ReportField> attributes = measures.isEmpty()
                ? List.of()
                : definition.fields().stream()
                        .filter(f -> f.role() == FieldRole.ATTRIBUTE)
                        .filter(ReportField::defaultColumn)
                        .toList();

        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder(512);

        // ---- SELECT -------------------------------------------------
        // Order matters: groups first, because GROUP BY references them by
        // ordinal. Attributes and measures must follow.
        List<String> selectParts = new ArrayList<>();
        for (ReportField field : groups) {
            selectParts.add(field.sqlExpression() + " AS " + quoteAlias(field.fieldKey()));
        }
        for (ReportField field : attributes) {
            selectParts.add(field.sqlExpression() + " AS " + quoteAlias(field.fieldKey()));
        }
        for (ReportField field : measures) {
            selectParts.add(field.selectExpression() + " AS " + quoteAlias(field.fieldKey()));
        }
        sql.append("SELECT ").append(String.join(", ", selectParts));

        // ---- FROM ---------------------------------------------------
        sql.append(" FROM ").append(source.fromSql().replace(SCHEMA_TOKEN, schema));

        // ---- WHERE --------------------------------------------------
        List<String> predicates = new ArrayList<>();

        if (source.basePredicate() != null && !source.basePredicate().isBlank()) {
            predicates.add("(" + source.basePredicate().replace(SCHEMA_TOKEN, schema) + ")");
        }

        // Non-bypassable isolation predicate. Always present, always derived
        // from `scope` rather than from the request.
        //
        // Which predicate depends on how the source is isolated:
        //   company-keyed public tables -> company_id predicate
        //   per-tenant schema           -> branch predicate
        // A DB check constraint (V205) refuses a source that declares neither,
        // so this if/else is exhaustive by construction.
        if (source.isCompanyScoped()) {
            predicates.add(source.companyColumn() + " = :__scopeCompanyId");
            params.addValue("__scopeCompanyId", scope.companyId());
        } else {
            // A NULL branch means different things in different sources. On a
            // general ledger line it means "company level" — a real row that a
            // company-wide reader must see, and that a plain IN would silently
            // drop, quietly understating every total. On a branch-sharded
            // source it would mean corrupt data. So NULL is admitted only when
            // the definition says the source has company-level rows AND the
            // caller holds a company-wide grant. The engine decides; the
            // definition only describes the data.
            if (source.branchAllowsNull() && scope.companyWide()) {
                predicates.add("(" + source.branchColumn() + " IS NULL OR "
                        + source.branchColumn() + " IN (:__scopeBranchIds))");
            } else {
                predicates.add(source.branchColumn() + " IN (:__scopeBranchIds)");
            }
            params.addValue("__scopeBranchIds", scope.branchIds());
        }

        // Mandatory bounded date range: an unbounded scan of a multi-year
        // tenant is how a reporting query takes the POS down with it.
        if (definition.requiresDateRange()) {
            predicates.add(source.dateColumn() + " >= :__dateFrom");
            predicates.add(source.dateColumn() + " <= :__dateTo");
            params.addValue("__dateFrom", java.sql.Date.valueOf(request.dateFrom()));
            params.addValue("__dateTo", java.sql.Date.valueOf(request.dateTo()));
        }

        for (Map.Entry<String, Object> entry : request.filters().entrySet()) {
            ReportFilter filter = definition.filter(entry.getKey())
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "REPORT_UNKNOWN_FILTER",
                            "Unknown filter: " + entry.getKey()));
            Object value = entry.getValue();
            if (value == null || (value instanceof String s && s.isBlank())) {
                continue;
            }
            predicates.add("(" + filter.sqlPredicate() + ")");
            params.addValue(filter.filterKey(), value);
        }

        for (ReportFilter filter : definition.filters()) {
            if (filter.required() && !params.hasValue(filter.filterKey())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_FILTER_REQUIRED",
                        "Filter is required: " + filter.filterKey());
            }
        }

        sql.append(" WHERE ").append(String.join(" AND ", predicates));

        // ---- GROUP BY -----------------------------------------------
        // Group by ordinal rather than by expression: the expressions are
        // already in the SELECT list, and repeating them doubles the chance of
        // a definition typo producing a subtly different grouping.
        if (!groups.isEmpty() && !measures.isEmpty()) {
            List<String> ordinals = new ArrayList<>(groups.size());
            for (int i = 1; i <= groups.size(); i++) {
                ordinals.add(String.valueOf(i));
            }
            sql.append(" GROUP BY ").append(String.join(", ", ordinals));
        }

        // ---- ORDER BY -----------------------------------------------
        sql.append(" ORDER BY ").append(buildOrderBy(definition, request, groups, measures));

        // ---- LIMIT --------------------------------------------------
        int limit = clampLimit(definition, request.limit());
        sql.append(" LIMIT :__limit OFFSET :__offset");
        params.addValue("__limit", limit + 1);   // +1 row detects truncation
        params.addValue("__offset", Math.max(0, request.offset()));

        return new CompiledReport(sql.toString(), params, groups, attributes, measures, mode, limit);
    }

    /**
     * A COUNT over the same predicates, used only when the client asks for a
     * total. Kept separate so the common path never pays for it.
     */
    public CompiledReport compileCount(ReportDefinition definition,
                                       ReportRunRequest request,
                                       ReportScope scope) {
        CompiledReport base = compile(definition, request, scope);
        String inner = base.sql()
                .substring(0, base.sql().indexOf(" ORDER BY "));
        return new CompiledReport("SELECT COUNT(*) FROM (" + inner + ") t",
                base.parameters(), base.groups(), base.attributes(), base.measures(),
                base.sourceMode(), base.limit());
    }

    // -----------------------------------------------------------------

    private List<ReportField> resolveGroups(ReportDefinition definition, ReportRunRequest request) {
        if (request.groupBy() == null || request.groupBy().isEmpty()) {
            return definition.defaultGroups();
        }
        // Deduplicate while preserving order: a repeated group would produce a
        // valid but nonsensical GROUP BY.
        Set<String> seen = new LinkedHashSet<>(request.groupBy());
        List<ReportField> resolved = new ArrayList<>(seen.size());
        for (String key : seen) {
            ReportField field = definition.field(key)
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "REPORT_UNKNOWN_FIELD",
                            "Unknown grouping field: " + key));
            if (field.isMeasure()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_INVALID_GROUPING",
                        "Cannot group by a measure: " + key);
            }
            resolved.add(field);
        }
        return resolved;
    }

    private List<ReportField> resolveMeasures(ReportDefinition definition, ReportRunRequest request) {
        if (request.measures() == null || request.measures().isEmpty()) {
            return definition.defaultMeasures();
        }
        Set<String> seen = new LinkedHashSet<>(request.measures());
        List<ReportField> resolved = new ArrayList<>(seen.size());
        for (String key : seen) {
            ReportField field = definition.field(key)
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "REPORT_UNKNOWN_FIELD",
                            "Unknown measure: " + key));
            if (!field.isMeasure()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_INVALID_MEASURE",
                        "Not a measure: " + key);
            }
            resolved.add(field);
        }
        return resolved;
    }

    private String buildOrderBy(ReportDefinition definition,
                                ReportRunRequest request,
                                List<ReportField> groups,
                                List<ReportField> measures) {
        String requestedKey = request.sortBy();
        boolean descending = request.sortDescending();

        if (requestedKey != null && !requestedKey.isBlank()) {
            ReportField field = definition.field(requestedKey)
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "REPORT_UNKNOWN_FIELD",
                            "Unknown sort field: " + requestedKey));
            if (!field.sortable()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_FIELD_NOT_SORTABLE",
                        "Field is not sortable: " + requestedKey);
            }
            // The field must be in the projection, otherwise Postgres rejects
            // the ORDER BY on a grouped query.
            boolean projected = groups.stream().anyMatch(f -> f.fieldKey().equals(requestedKey))
                    || measures.stream().anyMatch(f -> f.fieldKey().equals(requestedKey));
            if (!projected) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_SORT_NOT_PROJECTED",
                        "Sort field must also be selected: " + requestedKey);
            }
            return quoteAlias(requestedKey) + (descending ? " DESC" : " ASC") + " NULLS LAST";
        }

        // Default: biggest measure first, else the first grouping.
        if (!measures.isEmpty()) {
            return quoteAlias(measures.get(0).fieldKey()) + " DESC NULLS LAST";
        }
        return quoteAlias(groups.get(0).fieldKey()) + " ASC NULLS LAST";
    }

    private int clampLimit(ReportDefinition definition, Integer requested) {
        if (requested == null || requested <= 0) {
            return definition.defaultRowLimit();
        }
        return Math.min(requested, definition.maxRowLimit());
    }

    /**
     * Aliases come from {@code field_key}, which the DB constrains to
     * {@code ^[a-z][a-z0-9_]*$}. Quoting is belt and braces so a future
     * relaxation of that constraint cannot become an injection.
     */
    private String quoteAlias(String fieldKey) {
        TenantSqlIdentifiers.requireIdentifier(fieldKey, "fieldKey");
        return "\"" + fieldKey + "\"";
    }

    /** A ready-to-execute statement plus the metadata needed to shape the result. */
    public record CompiledReport(String sql,
                                 MapSqlParameterSource parameters,
                                 List<ReportField> groups,
                                 List<ReportField> attributes,
                                 List<ReportField> measures,
                                 SourceMode sourceMode,
                                 int limit) {

        /** Column order exactly as the SELECT list emits it. */
        public List<ReportField> projection() {
            List<ReportField> all = new ArrayList<>(groups.size() + attributes.size() + measures.size());
            all.addAll(groups);
            all.addAll(attributes);
            all.addAll(measures);
            return all;
        }
    }

    /**
     * A validated run request. Dates are mandatory when the definition requires
     * a range; {@link ReportEngineService} applies defaults before compiling.
     */
    public record ReportRunRequest(LocalDate dateFrom,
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
    }
}
