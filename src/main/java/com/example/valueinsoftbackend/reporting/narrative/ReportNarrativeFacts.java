package com.example.valueinsoftbackend.reporting.narrative;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The closed set of figures a narrative is permitted to mention.
 *
 * <p>This record is the contract behind the one rule the narrative layer
 * exists to uphold: <em>statistics detect, the language model explains</em>.
 * Everything here is computed in Java or SQL from a result the engine already
 * produced. The model receives this and nothing else, and
 * {@link NarrativeNumberGuard} later checks the generated prose against it.
 *
 * <p>A model that is free to do its own arithmetic will occasionally get it
 * wrong, and a wrong number wearing the authority of the accounting system is
 * worse than no narrative at all — the entire value of this product is that
 * its numbers can be trusted. So the model is given the answers and asked only
 * to choose which ones matter and say why.
 */
public record ReportNarrativeFacts(
        String reportKey,
        String category,
        LocalDate dateFrom,
        LocalDate dateTo,
        int dayCount,
        int rowCount,
        boolean truncated,

        /** Grand totals per measure, exactly as the engine computed them. */
        Map<String, BigDecimal> totals,

        /** Same measures over the immediately preceding window of equal length. */
        Map<String, BigDecimal> priorTotals,

        /** Percentage change per measure, null where a prior figure is absent or zero. */
        Map<String, BigDecimal> changePercent,

        /** Highest-contributing rows on the primary measure. */
        List<RankedRow> topRows,

        /** Lowest-contributing rows, omitted when the result is too small for the distinction to mean anything. */
        List<RankedRow> bottomRows,

        /** Share of the primary measure held by the top rows — a concentration signal. */
        BigDecimal topConcentrationPercent,

        /** Anomalies the statistical detector already flagged inside this window. */
        List<FlaggedAnomaly> anomalies,

        /** Ledger cross-check outcome, when the report has a reconciliation rule. */
        String reconciliationStatus,
        BigDecimal reconciliationVariance,

        String primaryMeasureKey,
        String primaryDimensionKey,
        String currencyCode
) {

    /** One ranked contributor. */
    public record RankedRow(String label, BigDecimal value, BigDecimal sharePercent) {
    }

    /** One already-detected anomaly. Never derived here — read from report_anomaly. */
    public record FlaggedAnomaly(LocalDate day,
                                 String branchName,
                                 String metricKey,
                                 BigDecimal actual,
                                 BigDecimal expected,
                                 BigDecimal deviationPercent,
                                 String direction,
                                 String severity) {
    }

    /**
     * Every numeric value in this bundle, as a flat list.
     *
     * <p>This is the allow-list the guard checks generated prose against. It is
     * deliberately generated from the same object the prompt was built from, so
     * the two can never drift: if a figure is added to the prompt it is
     * automatically permitted, and if one is removed it is automatically
     * forbidden.
     */
    public List<BigDecimal> permittedNumbers() {
        List<BigDecimal> numbers = new ArrayList<>();

        numbers.add(BigDecimal.valueOf(dayCount));
        numbers.add(BigDecimal.valueOf(rowCount));

        addAll(numbers, totals);
        addAll(numbers, priorTotals);
        addAll(numbers, changePercent);

        add(numbers, topConcentrationPercent);
        add(numbers, reconciliationVariance);

        for (RankedRow row : safe(topRows)) {
            add(numbers, row.value());
            add(numbers, row.sharePercent());
        }
        for (RankedRow row : safe(bottomRows)) {
            add(numbers, row.value());
            add(numbers, row.sharePercent());
        }
        for (FlaggedAnomaly anomaly : safe(anomalies)) {
            add(numbers, anomaly.actual());
            add(numbers, anomaly.expected());
            add(numbers, anomaly.deviationPercent());
        }

        // Dates carry numbers a narrative will legitimately restate ("in the
        // 14 days to 30 March"). Permitting the components keeps the guard from
        // rejecting an otherwise faithful sentence.
        if (dateFrom != null) {
            numbers.add(BigDecimal.valueOf(dateFrom.getYear()));
            numbers.add(BigDecimal.valueOf(dateFrom.getMonthValue()));
            numbers.add(BigDecimal.valueOf(dateFrom.getDayOfMonth()));
        }
        if (dateTo != null) {
            numbers.add(BigDecimal.valueOf(dateTo.getYear()));
            numbers.add(BigDecimal.valueOf(dateTo.getMonthValue()));
            numbers.add(BigDecimal.valueOf(dateTo.getDayOfMonth()));
        }
        for (FlaggedAnomaly anomaly : safe(anomalies)) {
            if (anomaly.day() != null) {
                numbers.add(BigDecimal.valueOf(anomaly.day().getYear()));
                numbers.add(BigDecimal.valueOf(anomaly.day().getMonthValue()));
                numbers.add(BigDecimal.valueOf(anomaly.day().getDayOfMonth()));
            }
        }
        numbers.add(BigDecimal.valueOf(safe(anomalies).size()));
        numbers.add(BigDecimal.valueOf(safe(topRows).size()));

        return numbers;
    }

    /** Is there enough here for a narrative to be worth generating at all? */
    public boolean hasSubstance() {
        return rowCount > 0 && (!totals.isEmpty() || !safe(anomalies).isEmpty());
    }

    public BigDecimal primaryTotal() {
        if (primaryMeasureKey == null) {
            return null;
        }
        return totals.get(primaryMeasureKey);
    }

    public BigDecimal primaryChangePercent() {
        if (primaryMeasureKey == null) {
            return null;
        }
        return changePercent.get(primaryMeasureKey);
    }

    private static void addAll(List<BigDecimal> target, Map<String, BigDecimal> source) {
        if (source == null) {
            return;
        }
        for (BigDecimal value : source.values()) {
            add(target, value);
        }
    }

    private static void add(List<BigDecimal> target, BigDecimal value) {
        if (value != null) {
            target.add(value);
        }
    }

    private static <T> List<T> safe(List<T> value) {
        return value == null ? List.of() : value;
    }

    /** A JSON-friendly view for storage in {@code report_narrative.facts_json} and for the prompt. */
    public Map<String, Object> asMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("reportKey", reportKey);
        map.put("category", category);
        map.put("dateFrom", dateFrom == null ? null : dateFrom.toString());
        map.put("dateTo", dateTo == null ? null : dateTo.toString());
        map.put("dayCount", dayCount);
        map.put("rowCount", rowCount);
        map.put("truncated", truncated);
        map.put("currencyCode", currencyCode);
        map.put("primaryMeasure", primaryMeasureKey);
        map.put("primaryDimension", primaryDimensionKey);
        map.put("totals", totals);
        map.put("priorPeriodTotals", priorTotals);
        map.put("changePercent", changePercent);
        map.put("topContributors", rankedAsMaps(topRows));
        map.put("bottomContributors", rankedAsMaps(bottomRows));
        map.put("topConcentrationPercent", topConcentrationPercent);
        map.put("anomalies", anomaliesAsMaps());
        map.put("reconciliationStatus", reconciliationStatus);
        map.put("reconciliationVariance", reconciliationVariance);
        return map;
    }

    private List<Map<String, Object>> rankedAsMaps(List<RankedRow> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RankedRow row : safe(rows)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", row.label());
            item.put("value", row.value());
            item.put("sharePercent", row.sharePercent());
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> anomaliesAsMaps() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (FlaggedAnomaly anomaly : safe(anomalies)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("day", anomaly.day() == null ? null : anomaly.day().toString());
            item.put("branch", anomaly.branchName());
            item.put("metric", anomaly.metricKey());
            item.put("actual", anomaly.actual());
            item.put("expected", anomaly.expected());
            item.put("deviationPercent", anomaly.deviationPercent());
            item.put("direction", anomaly.direction());
            item.put("severity", anomaly.severity());
            out.add(item);
        }
        return out;
    }
}
