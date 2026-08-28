package com.example.valueinsoftbackend.reporting.api;

import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.SourceMode;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Wire contracts for the reporting API.
 *
 * <p>Every report returns the same response shape regardless of module or view
 * mode. That is the whole point of the engine: one frontend viewer can render
 * all 155 reports because it only ever parses this.
 */
public final class ReportApiModels {

    private ReportApiModels() {
    }

    // -----------------------------------------------------------------
    // Requests
    // -----------------------------------------------------------------

    /**
     * @param branchIds branches to include; may only narrow what the role
     *                  permits. Empty or omitted means "everything I can see".
     */
    public record RunRequest(@Positive Integer companyId,
                             LocalDate dateFrom,
                             LocalDate dateTo,
                             List<Integer> branchIds,
                             List<String> groupBy,
                             List<String> measures,
                             Map<String, Object> filters,
                             String sortBy,
                             Boolean sortDescending,
                             @Min(1) Integer limit,
                             @Min(0) Integer offset,
                             String sourceMode) {

        public SourceMode resolvedSourceMode() {
            if (sourceMode == null || sourceMode.isBlank()) {
                return null;
            }
            try {
                return SourceMode.of(sourceMode);
            } catch (IllegalArgumentException e) {
                // Unknown mode falls back to the definition default rather than
                // 400: the client asking for a mode we retired should still get
                // its report.
                return null;
            }
        }

        public boolean descending() {
            return sortDescending == null || sortDescending;
        }

        public int offsetOrZero() {
            return offset == null ? 0 : offset;
        }
    }

    // -----------------------------------------------------------------
    // Responses
    // -----------------------------------------------------------------

    /** One entry in the catalog, already filtered to what the caller may run. */
    public record CatalogEntry(String reportKey,
                               String moduleId,
                               String category,
                               String titleKey,
                               String descriptionKey,
                               String engineType,
                               String defaultViewMode,
                               boolean supportsPivot,
                               boolean supportsChart,
                               boolean supportsExport,
                               boolean supportsSchedule,
                               boolean supportsNarrative,
                               boolean supportsForecast,
                               String accuracyNoteKey,
                               String status,
                               int sortOrder) {
    }

    public record CatalogResponse(int companyId, int reportCount, List<CatalogEntry> reports) {
    }

    /** A selectable column, as the filter bar and column chooser need it. */
    public record FieldDescriptor(String fieldKey,
                                  String role,
                                  String labelKey,
                                  String dataType,
                                  String aggregation,
                                  String displayFormat,
                                  boolean defaultGroup,
                                  boolean defaultMeasure,
                                  boolean defaultColumn,
                                  boolean sortable,
                                  String drillReportKey,
                                  String drillFilterKey,
                                  int sortOrder) {
    }

    public record FilterDescriptor(String filterKey,
                                   String labelKey,
                                   String widget,
                                   String dataType,
                                   boolean required,
                                   String defaultValue,
                                   List<String> options,
                                   int sortOrder) {
    }

    /** Drives the entire viewer UI: no report-specific frontend code. */
    public record SchemaResponse(String reportKey,
                                 String moduleId,
                                 String category,
                                 String titleKey,
                                 String descriptionKey,
                                 String engineType,
                                 String defaultViewMode,
                                 boolean requiresDateRange,
                                 int maxRangeDays,
                                 int defaultRowLimit,
                                 int maxRowLimit,
                                 boolean supportsPivot,
                                 boolean supportsChart,
                                 boolean supportsExport,
                                 /**
                                  * False for row-level registers and ledgers,
                                  * where a summary would only restate the
                                  * totals row (V210). The UI hides the button
                                  * rather than offering something it knows is
                                  * not worth pressing.
                                  */
                                 boolean supportsNarrative,
                                 String accuracyNoteKey,
                                 List<FieldDescriptor> fields,
                                 List<FilterDescriptor> filters,
                                 List<Integer> availableBranchIds) {
    }

    public record ResultMeta(List<String> columns,
                             List<FieldDescriptor> fields,
                             String currency,
                             String generatedAt,
                             String dataFreshness,
                             String sourceMode,
                             boolean cacheHit,
                             int rowCount,
                             boolean truncated,
                             long durationMs) {
    }

    /**
     * @param scopeNarrowedByRole true when the engine reduced the requested
     *                            branch set. Surfaced so the UI can say
     *                            "showing your branch only" instead of leaving
     *                            a manager wondering why totals look small.
     */
    public record ResultScope(int companyId,
                              List<Integer> effectiveBranchIds,
                              boolean scopeNarrowedByRole) {
    }

    public record AppliedFilters(String dateFrom, String dateTo, Map<String, Object> values) {
    }

    /** Placeholder until Phase 3; present from day one so the contract never changes shape. */
    public record InsightBlock(String status, String narrative, List<String> anomalies, String method) {

        public static InsightBlock notEnabled() {
            return new InsightBlock("disabled", null, List.of(), null);
        }
    }

    /**
     * Whether this report's headline figure agrees with the general ledger.
     *
     * @param status one of matched | variance | not_applicable | error
     */
    public record ReconciliationBlock(String status,
                                      String ruleKey,
                                      String description,
                                      BigDecimal reportTotal,
                                      BigDecimal glTotal,
                                      BigDecimal difference) {
    }

    public record RunResponse(String reportKey,
                              ResultMeta meta,
                              ResultScope scope,
                              AppliedFilters filters,
                              List<Map<String, Object>> rows,
                              Map<String, BigDecimal> totals,
                              ReconciliationBlock reconciliation,
                              InsightBlock insight) {
    }
}
