package com.example.valueinsoftbackend.reporting.job;

import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

/**
 * Executes the SQL-side reporting fact refresh for a single tenant.
 *
 * <p>All aggregation logic lives in the database functions created by Flyway
 * V197 ({@code rpt_refresh_fact_*_daily}). This class only chooses windows,
 * bounds the work, and records outcomes — deliberately, so that the definition
 * of a fact stays next to the data it summarizes and can be verified with a
 * plain SQL query.
 *
 * <p>The refresh functions are delete-then-insert over the requested window, so
 * every call is idempotent and any window may be re-run safely.
 */
@Service
@Slf4j
public class ReportFactRefreshService {

    private final JdbcTemplate jdbcTemplate;

    public ReportFactRefreshService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Refreshes every daily fact for one tenant over an inclusive date window.
     *
     * @return rows written across all facts, or 0 when the tenant has nothing to aggregate
     */
    public long refreshTenant(int companyId, LocalDate from, LocalDate to) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        if (from == null || to == null || from.isAfter(to)) {
            throw new IllegalArgumentException("Invalid refresh window: " + from + " .. " + to);
        }

        String schemaName = TenantSqlIdentifiers.companySchema(companyId);
        long started = System.currentTimeMillis();

        Long written = jdbcTemplate.queryForObject(
                "SELECT public.rpt_refresh_all_facts_for_tenant(?, ?, ?, ?)",
                Long.class,
                schemaName, companyId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));

        long elapsed = System.currentTimeMillis() - started;
        long rows = written == null ? 0L : written;
        log.debug("Reporting fact refresh companyId={} window={}..{} rows={} elapsedMs={}",
                companyId, from, to, rows, elapsed);
        return rows;
    }

    /**
     * Ensures the tenant's semantic-layer views and fact tables exist.
     *
     * <p>Used by the nightly repair pass so a tenant provisioned while an older
     * build was deployed, or one whose views were cascade-dropped by a branch
     * deletion, self-heals without manual intervention.
     */
    public void ensureTenantObjects(int companyId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String schemaName = TenantSqlIdentifiers.companySchema(companyId);
        // queryForList rather than queryForObject: both functions return VOID,
        // so there is no value to map, and update() is invalid for a SELECT.
        jdbcTemplate.queryForList("SELECT public.ensure_reporting_views_for_tenant(?, ?)", schemaName, companyId);
        jdbcTemplate.queryForList("SELECT public.ensure_reporting_facts_for_tenant(?, ?)", schemaName, companyId);
    }

    /** Records a failed refresh so {@code ops.report_usage} and alerting can see a stalled tenant. */
    public void markFailed(int companyId, String factName, LocalDate from, LocalDate to, String error) {
        try {
            jdbcTemplate.update("""
                    INSERT INTO public.rpt_fact_watermark
                        (company_id, fact_name, last_refreshed_at, refreshed_from, refreshed_to,
                         rows_written, last_status, last_error)
                    VALUES (?, ?, NOW(), ?, ?, 0, 'failed', ?)
                    ON CONFLICT (company_id, fact_name) DO UPDATE
                    SET last_refreshed_at = NOW(),
                        last_status       = 'failed',
                        last_error        = EXCLUDED.last_error
                    """,
                    companyId, factName,
                    java.sql.Date.valueOf(from), java.sql.Date.valueOf(to),
                    error == null ? "unknown" : error.substring(0, Math.min(error.length(), 1000)));
        } catch (RuntimeException e) {
            log.warn("Could not record fact refresh failure companyId={} fact={}", companyId, factName, e);
        }
    }
}
