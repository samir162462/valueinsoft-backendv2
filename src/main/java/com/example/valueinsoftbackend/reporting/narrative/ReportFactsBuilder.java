package com.example.valueinsoftbackend.reporting.narrative;

import com.example.valueinsoftbackend.reporting.engine.ReportEngineService;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService.ReportResult;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes the fact bundle a narrative is allowed to speak from.
 *
 * <p>Every figure the model will ever print originates here, in ordinary Java
 * arithmetic over a result the engine already produced, or in SQL against
 * tables the statistical layer already wrote. Nothing in the narrative path
 * downstream of this class is permitted to invent a number.
 *
 * <p>Two deliberate refusals, both of which prevent a confident-sounding lie:
 * <ul>
 *   <li><b>A truncated page gets no comparisons.</b> Shares, concentration and
 *       period-over-period change computed from the first 500 of 40,000 rows
 *       are arithmetic about the page, not the business, and no caveat attached
 *       to prose survives being read quickly.</li>
 *   <li><b>Non-additive measures are never totalled or compared.</b> The engine
 *       already omits averages from its totals for this reason; re-deriving
 *       them here would reintroduce exactly the error it avoids.</li>
 * </ul>
 */
@Component
@Slf4j
public class ReportFactsBuilder {

    /** Enough contributors to show a shape, few enough that the prompt stays cheap. */
    private static final int RANK_LIMIT = 5;

    /**
     * Below this many rows, "top" and "bottom" describe the same handful of
     * things and a ranking says nothing. Six is the smallest count where a top
     * three and a bottom three do not overlap.
     */
    private static final int MIN_ROWS_FOR_BOTTOM = 6;

    private final NamedParameterJdbcTemplate namedJdbc;
    private final ReportEngineService engineService;

    public ReportFactsBuilder(NamedParameterJdbcTemplate namedJdbc, ReportEngineService engineService) {
        this.namedJdbc = namedJdbc;
        this.engineService = engineService;
    }

    public ReportNarrativeFacts build(ReportResult result,
                                      ReportEngineService.ReportRunCommand command,
                                      String authenticatedName,
                                      String currencyCode) {
        ReportDefinition definition = result.definition();

        String primaryMeasure = primaryMeasureKey(result);
        String primaryDimension = primaryDimensionKey(result);

        int dayCount = result.dateFrom() == null || result.dateTo() == null
                ? 0
                : (int) ChronoUnit.DAYS.between(result.dateFrom(), result.dateTo()) + 1;

        Map<String, BigDecimal> totals = new LinkedHashMap<>(result.totals());

        // A partial page cannot honestly be compared to anything.
        boolean comparable = !result.truncated();

        Map<String, BigDecimal> priorTotals = comparable
                ? priorPeriodTotals(result, command, authenticatedName, dayCount)
                : Map.of();
        Map<String, BigDecimal> change = changePercent(totals, priorTotals);

        List<ReportNarrativeFacts.RankedRow> top = List.of();
        List<ReportNarrativeFacts.RankedRow> bottom = List.of();
        BigDecimal concentration = null;

        if (comparable && primaryMeasure != null && primaryDimension != null) {
            List<ReportNarrativeFacts.RankedRow> ranked =
                    rank(result, primaryDimension, primaryMeasure, totals.get(primaryMeasure));
            top = head(ranked, RANK_LIMIT);
            if (ranked.size() >= MIN_ROWS_FOR_BOTTOM) {
                bottom = tail(ranked, Math.min(3, ranked.size() - RANK_LIMIT));
            }
            concentration = sumShare(top);
        }

        List<ReportNarrativeFacts.FlaggedAnomaly> anomalies =
                loadAnomalies(result.scope().companyId(), result.dateFrom(), result.dateTo());

        return new ReportNarrativeFacts(
                definition.reportKey(),
                definition.category(),
                result.dateFrom(),
                result.dateTo(),
                dayCount,
                result.rows().size(),
                result.truncated(),
                totals,
                priorTotals,
                change,
                top,
                bottom,
                concentration,
                anomalies,
                result.reconciliation() == null ? null : result.reconciliation().statusName(),
                result.reconciliation() == null ? null : result.reconciliation().difference(),
                primaryMeasure,
                primaryDimension,
                currencyCode);
    }

    // -----------------------------------------------------------------
    // Prior period
    // -----------------------------------------------------------------

    /**
     * Re-runs the same question over the immediately preceding window of equal
     * length.
     *
     * <p>Equal length rather than "last month" on purpose: comparing a 14-day
     * window to a 31-day one produces a change figure that is mostly an
     * artefact of the calendar, and a reader has no way to tell that from a
     * real movement.
     *
     * <p>Runs through {@link ReportEngineService} rather than a bespoke query so
     * the comparison inherits the same authorization, the same scope and the
     * same SQL. A prior-period figure computed by a second code path would
     * eventually disagree with the report it is being compared against.
     */
    private Map<String, BigDecimal> priorPeriodTotals(ReportResult result,
                                                      ReportEngineService.ReportRunCommand command,
                                                      String authenticatedName,
                                                      int dayCount) {
        if (!result.definition().requiresDateRange() || dayCount <= 0
                || result.dateFrom() == null || result.totals().isEmpty()) {
            return Map.of();
        }

        LocalDate priorTo = result.dateFrom().minusDays(1);
        LocalDate priorFrom = priorTo.minusDays(dayCount - 1L);

        try {
            ReportResult prior = engineService.run(authenticatedName, result.definition().reportKey(),
                    new ReportEngineService.ReportRunCommand(
                            command.companyId(),
                            priorFrom,
                            priorTo,
                            command.branchIds(),
                            command.groupBy(),
                            command.measures(),
                            command.filters(),
                            command.sortBy(),
                            command.sortDescending(),
                            command.limit(),
                            0,
                            command.sourceMode()));

            // If the comparison window itself truncated, its totals are a
            // partial sum and comparing them would manufacture a decline that
            // is really just paging.
            if (prior.truncated()) {
                return Map.of();
            }
            return prior.totals();
        } catch (RuntimeException e) {
            // A missing comparison is a smaller loss than a failed report.
            log.debug("Prior-period comparison unavailable for {}: {}",
                    result.definition().reportKey(), e.getMessage());
            return Map.of();
        }
    }

    private Map<String, BigDecimal> changePercent(Map<String, BigDecimal> current,
                                                  Map<String, BigDecimal> prior) {
        Map<String, BigDecimal> change = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> entry : current.entrySet()) {
            BigDecimal before = prior.get(entry.getKey());
            BigDecimal now = entry.getValue();
            if (before == null || now == null || before.signum() == 0) {
                // Growth from zero is not a percentage. Reporting it as one
                // ("up 100%") understates a start from nothing, and reporting
                // infinity is worse; the absolute figures are already present
                // and say it plainly.
                continue;
            }
            change.put(entry.getKey(), now.subtract(before)
                    .multiply(BigDecimal.valueOf(100))
                    .divide(before.abs(), 1, RoundingMode.HALF_UP));
        }
        return change;
    }

    // -----------------------------------------------------------------
    // Ranking
    // -----------------------------------------------------------------

    private List<ReportNarrativeFacts.RankedRow> rank(ReportResult result,
                                                      String dimensionKey,
                                                      String measureKey,
                                                      BigDecimal total) {
        List<ReportNarrativeFacts.RankedRow> ranked = new ArrayList<>();
        for (Map<String, Object> row : result.rows()) {
            Object rawValue = row.get(measureKey);
            if (!(rawValue instanceof Number number)) {
                continue;
            }
            Object rawLabel = row.get(dimensionKey);
            String label = rawLabel == null ? "—" : String.valueOf(rawLabel);

            BigDecimal value = new BigDecimal(number.toString());
            BigDecimal share = (total == null || total.signum() == 0)
                    ? null
                    : value.multiply(BigDecimal.valueOf(100))
                           .divide(total.abs(), 1, RoundingMode.HALF_UP);

            ranked.add(new ReportNarrativeFacts.RankedRow(label, value, share));
        }
        ranked.sort(Comparator.comparing(ReportNarrativeFacts.RankedRow::value).reversed());
        return ranked;
    }

    private List<ReportNarrativeFacts.RankedRow> head(List<ReportNarrativeFacts.RankedRow> rows, int n) {
        return rows.size() <= n ? List.copyOf(rows) : List.copyOf(rows.subList(0, n));
    }

    private List<ReportNarrativeFacts.RankedRow> tail(List<ReportNarrativeFacts.RankedRow> rows, int n) {
        if (n <= 0) {
            return List.of();
        }
        return List.copyOf(rows.subList(Math.max(0, rows.size() - n), rows.size()));
    }

    private BigDecimal sumShare(List<ReportNarrativeFacts.RankedRow> rows) {
        BigDecimal sum = BigDecimal.ZERO;
        boolean any = false;
        for (ReportNarrativeFacts.RankedRow row : rows) {
            if (row.sharePercent() != null) {
                sum = sum.add(row.sharePercent());
                any = true;
            }
        }
        return any ? sum.setScale(1, RoundingMode.HALF_UP) : null;
    }

    // -----------------------------------------------------------------
    // Anomalies
    // -----------------------------------------------------------------

    /**
     * Reads anomalies the detector already flagged. Deliberately a read, not a
     * computation: the narrative must describe the same anomalies the anomaly
     * feed shows, or the two features will contradict each other in front of a
     * customer.
     */
    private List<ReportNarrativeFacts.FlaggedAnomaly> loadAnomalies(int companyId,
                                                                    LocalDate from,
                                                                    LocalDate to) {
        if (from == null || to == null) {
            return List.of();
        }
        try {
            return namedJdbc.query("""
                    SELECT a.observed_on,
                           COALESCE(b."branchName", 'Company') AS branch_name,
                           a.metric_key,
                           a.actual_value,
                           a.baseline_value,
                           -- Percentage against the baseline, computed here so
                           -- the narrative never has to divide. NULLIF guards a
                           -- zero baseline, which is a legitimate state for a
                           -- metric that is normally zero.
                           ROUND(
                               (a.actual_value - a.baseline_value) * 100.0
                               / NULLIF(ABS(a.baseline_value), 0), 1) AS deviation_percent,
                           a.direction,
                           a.severity
                      FROM public.report_anomaly a
                      LEFT JOIN public."Branch" b ON b."branchId" = a.branch_id
                     WHERE a.company_id = :companyId
                       AND a.observed_on BETWEEN :from AND :to
                       AND a.severity IN ('warning', 'critical')
                     ORDER BY CASE a.severity WHEN 'critical' THEN 0 ELSE 1 END,
                              a.robust_score DESC
                     LIMIT 8
                    """,
                    new MapSqlParameterSource()
                            .addValue("companyId", companyId)
                            .addValue("from", java.sql.Date.valueOf(from))
                            .addValue("to", java.sql.Date.valueOf(to)),
                    (rs, i) -> new ReportNarrativeFacts.FlaggedAnomaly(
                            rs.getDate("observed_on").toLocalDate(),
                            rs.getString("branch_name"),
                            rs.getString("metric_key"),
                            rs.getBigDecimal("actual_value"),
                            rs.getBigDecimal("baseline_value"),
                            rs.getBigDecimal("deviation_percent"),
                            rs.getString("direction"),
                            rs.getString("severity")));
        } catch (RuntimeException e) {
            log.debug("Anomaly lookup for narrative failed companyId={}: {}", companyId, e.getMessage());
            return List.of();
        }
    }

    // -----------------------------------------------------------------
    // Field selection
    // -----------------------------------------------------------------

    /**
     * The measure the story is about: the first additive one actually
     * projected. Non-additive aggregations are skipped because the engine does
     * not total them, so there is no grand figure for a share to be a share of.
     */
    private String primaryMeasureKey(ReportResult result) {
        for (ReportField field : result.projection()) {
            if (!field.isMeasure()) {
                continue;
            }
            String aggregation = field.aggregation() == null ? "" : field.aggregation().toLowerCase();
            if (aggregation.equals("sum") || aggregation.equals("count")
                    || aggregation.equals("count_distinct")) {
                if (result.totals().containsKey(field.fieldKey())) {
                    return field.fieldKey();
                }
            }
        }
        return null;
    }

    private String primaryDimensionKey(ReportResult result) {
        for (ReportField field : result.projection()) {
            if (field.isDimension()) {
                return field.fieldKey();
            }
        }
        return null;
    }
}
