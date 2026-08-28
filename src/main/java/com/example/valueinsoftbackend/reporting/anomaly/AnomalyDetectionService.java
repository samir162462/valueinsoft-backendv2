package com.example.valueinsoftbackend.reporting.anomaly;

import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Runs the seasonal-MAD detector (Flyway V208) for a tenant and date.
 *
 * <p>All of the statistics live in SQL. This class only chooses dates, bounds
 * the work and records outcomes — deliberately, so the definition of an
 * anomaly stays next to the data and can be checked with a plain query rather
 * than by reading Java.
 *
 * <p>Detection is idempotent: a unique index on
 * (company, branch, metric, date) means re-running a day updates the flag
 * instead of duplicating it, so a missed night can simply be re-detected.
 */
@Service
@Slf4j
public class AnomalyDetectionService {

    private final NamedParameterJdbcTemplate namedJdbc;
    private final int lookbackWeeks;
    private final int minSamples;
    private final BigDecimal thresholdMads;

    public AnomalyDetectionService(
            NamedParameterJdbcTemplate namedJdbc,
            @Value("${vls.reporting.anomaly.lookback-weeks:8}") int lookbackWeeks,
            @Value("${vls.reporting.anomaly.min-samples:4}") int minSamples,
            @Value("${vls.reporting.anomaly.threshold-mads:3.0}") String thresholdMads) {
        this.namedJdbc = namedJdbc;
        // Eight weeks of same-weekday history is six or seven usable points —
        // enough for a median to mean something without reaching so far back
        // that last quarter's trading pattern counts as "normal" today.
        this.lookbackWeeks = Math.max(3, lookbackWeeks);
        this.minSamples = Math.max(3, minSamples);
        this.thresholdMads = new BigDecimal(thresholdMads);
    }

    /** @return number of anomalies flagged or refreshed for that day */
    public int detectForDay(int companyId, LocalDate day) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");

        Integer flagged = namedJdbc.queryForObject("""
                SELECT public.rpt_detect_anomalies(
                    :companyId, :day, :lookbackWeeks, :minSamples, :thresholdMads)
                """,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("day", java.sql.Date.valueOf(day))
                        .addValue("lookbackWeeks", lookbackWeeks)
                        .addValue("minSamples", minSamples)
                        .addValue("thresholdMads", thresholdMads),
                Integer.class);

        return flagged == null ? 0 : flagged;
    }

    /**
     * Detects across a trailing window.
     *
     * <p>The window exists because a missed night must not become a permanent
     * blind spot, and because KPI rows for a day can be rebuilt later when a
     * late offline batch arrives — in which case yesterday's verdict deserves
     * revisiting.
     */
    public int detectWindow(int companyId, LocalDate from, LocalDate to) {
        int total = 0;
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            try {
                total += detectForDay(companyId, day);
            } catch (RuntimeException e) {
                // One bad day must not abort the rest of the window.
                log.warn("Anomaly detection failed companyId={} day={} reason={}",
                        companyId, day, e.getMessage());
            }
        }
        return total;
    }
}
