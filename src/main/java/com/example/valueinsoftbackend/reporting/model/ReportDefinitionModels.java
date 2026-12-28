package com.example.valueinsoftbackend.reporting.model;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Immutable in-memory shape of a report definition (Flyway tables from V198).
 *
 * <p>These records are the ONLY source of SQL identifiers and fragments the
 * engine will interpolate. They are loaded from {@code report_definition*},
 * which is Flyway-owned and never written from a request — that invariant is
 * what makes string interpolation safe here. Everything originating from a
 * request is bound as a named JDBC parameter instead.
 */
public final class ReportDefinitionModels {

    private ReportDefinitionModels() {
    }

    /** Where a report reads from. */
    public enum SourceMode {
        LIVE, FACT, SNAPSHOT;

        public static SourceMode of(String raw) {
            return raw == null ? LIVE : SourceMode.valueOf(raw.trim().toUpperCase());
        }

        public String dbValue() {
            return name().toLowerCase();
        }
    }

    /** How the result is shaped for the client. */
    public enum ViewMode {
        LIST, PIVOT, CHART;

        public static ViewMode of(String raw) {
            return raw == null ? LIST : ViewMode.valueOf(raw.trim().toUpperCase());
        }
    }

    public enum FieldRole { DIMENSION, MEASURE, ATTRIBUTE }

    /** Commercial depth tier, ordered. A tenant's plan mode must be >= the report's minimum. */
    public enum PlanMode {
        BASIC, STANDARD, ADVANCED;

        public static PlanMode of(String raw) {
            if (raw == null || raw.isBlank()) {
                return BASIC;
            }
            return PlanMode.valueOf(raw.trim().toUpperCase());
        }

        public boolean atLeast(PlanMode required) {
            return this.ordinal() >= required.ordinal();
        }
    }

    /**
     * A selectable column.
     *
     * @param sqlExpression raw SQL, Flyway-owned, interpolated verbatim into the SELECT list
     * @param aggregation   non-null exactly when role is MEASURE (enforced by a CHECK constraint)
     */
    public record ReportField(String fieldKey,
                              FieldRole role,
                              String labelKey,
                              String sqlExpression,
                              String dataType,
                              String aggregation,
                              String displayFormat,
                              boolean defaultGroup,
                              boolean defaultMeasure,
                              boolean defaultColumn,
                              boolean sortable,
                              boolean anomalyEnabled,
                              String drillReportKey,
                              String drillFilterKey,
                              int sortOrder) {

        /**
         * A drill link is only usable when both halves are present — the
         * target report and the filter on it that receives the clicked value.
         * A DB check constraint enforces the pairing; this is the read side.
         */
        public boolean hasDrill() {
            return drillReportKey != null && !drillReportKey.isBlank()
                    && drillFilterKey != null && !drillFilterKey.isBlank();
        }

        public boolean isMeasure() {
            return role == FieldRole.MEASURE;
        }

        public boolean isDimension() {
            return role == FieldRole.DIMENSION;
        }

        /** The aggregated or plain expression for this field, aliased to its key. */
        public String selectExpression() {
            if (!isMeasure()) {
                return sqlExpression;
            }
            return switch (aggregation.toLowerCase()) {
                case "calculated" -> sqlExpression;
                case "count" -> "COUNT(" + sqlExpression + ")";
                case "count_distinct" -> "COUNT(DISTINCT " + sqlExpression + ")";
                case "sum", "avg", "min", "max" -> aggregation.toUpperCase() + "(" + sqlExpression + ")";
                // Unreachable: the DB CHECK constraint restricts the value set.
                default -> throw new IllegalStateException("Unsupported aggregation: " + aggregation);
            };
        }
    }

    /**
     * An optional predicate the client may supply a value for.
     *
     * @param sqlPredicate must contain a named parameter matching {@code filterKey}
     */
    public record ReportFilter(String filterKey,
                               String labelKey,
                               String widget,
                               String dataType,
                               String sqlPredicate,
                               boolean required,
                               String defaultValue,
                               String optionsSource,
                               int sortOrder) {

        public boolean isMultiValue() {
            return "multiselect".equals(widget);
        }
    }

    /**
     * The FROM clause for one source mode.
     *
     * @param fromSql      contains {@code {{schema}}} placeholders resolved from the authenticated identity
     * @param dateColumn   qualified column the mandatory date range binds to
     * @param branchColumn qualified column the non-bypassable scope predicate binds to
     */
    /**
     * @param branchAllowsNull true when a NULL branch means "company level"
     *                         rather than "missing data" — general ledger
     *                         entries are the main case. Those rows are
     *                         included only for a company-wide grant; a
     *                         branch-scoped user must never see them, so the
     *                         engine decides, not the definition.
     */
    public record ReportSource(SourceMode mode,
                               String fromSql,
                               String basePredicate,
                               String dateColumn,
                               String branchColumn,
                               boolean branchAllowsNull,
                               String scopeMode,
                               String companyColumn) {

        /**
         * True when this source reads public tables keyed by {@code company_id}
         * rather than a per-tenant schema.
         *
         * <p>The two modes have different isolation mechanisms and the engine
         * must apply the right one: a schema-isolated source gets a branch
         * predicate, a company-keyed source gets a company predicate. Applying
         * neither would read every tenant's rows, which is why a DB check
         * constraint refuses a source that declares neither.
         */
        public boolean isCompanyScoped() {
            return "company".equals(scopeMode);
        }
    }

    /** A complete, resolved report definition. */
    public record ReportDefinition(String reportKey,
                                   String moduleId,
                                   String planModuleId,
                                   String capabilityKey,
                                   String category,
                                   String titleKey,
                                   String descriptionKey,
                                   String engineType,
                                   SourceMode defaultSourceMode,
                                   String defaultScope,
                                   PlanMode minPlanMode,
                                   ViewMode defaultViewMode,
                                   boolean supportsPivot,
                                   boolean supportsChart,
                                   boolean supportsExport,
                                   boolean supportsSchedule,
                                   boolean supportsNarrative,
                                   boolean supportsForecast,
                                   boolean requiresDateRange,
                                   int maxRangeDays,
                                   int defaultRowLimit,
                                   int maxRowLimit,
                                   int cacheTtlSeconds,
                                   String reconciliationRuleKey,
                                   String accuracyNoteKey,
                                   int sortOrder,
                                   String status,
                                   int definitionVersion,
                                   List<ReportField> fields,
                                   List<ReportFilter> filters,
                                   Map<SourceMode, ReportSource> sources) {

        public Optional<ReportField> field(String key) {
            return fields.stream().filter(f -> f.fieldKey().equals(key)).findFirst();
        }

        public Optional<ReportFilter> filter(String key) {
            return filters.stream().filter(f -> f.filterKey().equals(key)).findFirst();
        }

        public List<ReportField> defaultGroups() {
            return fields.stream().filter(ReportField::defaultGroup).toList();
        }

        public List<ReportField> defaultMeasures() {
            return fields.stream().filter(ReportField::defaultMeasure).toList();
        }

        /**
         * Resolves the source to read from, falling back to LIVE when the
         * requested mode has no definition. Falling back is deliberate: a
         * fact-mode report on a tenant whose refresh job is off must still
         * return correct numbers, just more slowly.
         */
        public ReportSource resolveSource(SourceMode requested) {
            ReportSource source = sources.get(requested);
            if (source != null) {
                return source;
            }
            ReportSource live = sources.get(SourceMode.LIVE);
            if (live != null) {
                return live;
            }
            throw new IllegalStateException("Report " + reportKey + " has no usable source definition");
        }

        /** Cache key component: any definition change must invalidate cached results and narratives. */
        public String versionTag() {
            return reportKey + ":v" + definitionVersion;
        }
    }
}
