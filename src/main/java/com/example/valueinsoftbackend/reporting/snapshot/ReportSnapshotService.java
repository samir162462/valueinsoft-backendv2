package com.example.valueinsoftbackend.reporting.snapshot;

import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Freezes report results for fiscal periods that are closed.
 *
 * <h2>Why a report needs to stop changing</h2>
 * Running last month's P&L today can return different numbers than running it
 * last week — a late journal, a back-dated offline order, a correction. For a
 * live dashboard that is right. For a statement that was printed, signed and
 * filed, it means the document and the system now disagree and nobody can tell
 * which one moved.
 *
 * <p>So once every fiscal period a window touches is {@code hard_closed}, the
 * first run stores the result and every run after that serves the stored copy.
 * Open periods are always computed live: a period that can still receive
 * postings has no business being cached.
 *
 * <h2>Identity is the whole question</h2>
 * A snapshot is keyed by report, definition version, window, branch scope and
 * filters. Two of those are easy to forget and both would serve a wrong
 * answer: a branch manager and an owner asking for the same month get
 * genuinely different numbers, and a report whose columns changed is a
 * different report.
 */
@Service
@Slf4j
public class ReportSnapshotService {

    private final NamedParameterJdbcTemplate namedJdbc;
    private final ObjectMapper objectMapper;

    public ReportSnapshotService(NamedParameterJdbcTemplate namedJdbc, ObjectMapper objectMapper) {
        this.namedJdbc = namedJdbc;
        this.objectMapper = objectMapper;
    }

    /** A stored result, already shaped the way the engine returns one. */
    public record StoredSnapshot(List<Map<String, Object>> rows,
                                 Map<String, BigDecimal> totals,
                                 java.time.Instant generatedAt) {
    }

    /**
     * Is this window fully inside closed fiscal periods?
     *
     * <p>Errs to {@code false}: a company with no fiscal calendar, or a window
     * running past the end of one, is treated as open. Caching a period that
     * can still change is the expensive mistake; recomputing one that cannot
     * is merely slower.
     */
    public boolean isClosedPeriod(int companyId, LocalDate from, LocalDate to) {
        try {
            Boolean closed = namedJdbc.queryForObject(
                    "SELECT public.rpt_period_is_closed(:companyId, :from, :to)",
                    new MapSqlParameterSource()
                            .addValue("companyId", companyId)
                            .addValue("from", java.sql.Date.valueOf(from))
                            .addValue("to", java.sql.Date.valueOf(to)),
                    Boolean.class);
            return Boolean.TRUE.equals(closed);
        } catch (RuntimeException e) {
            log.warn("Could not determine period closure for company {}: {}", companyId, e.getMessage());
            return false;
        }
    }

    public StoredSnapshot find(int companyId,
                               String reportKey,
                               int definitionVersion,
                               LocalDate from,
                               LocalDate to,
                               String scopeHash,
                               String filterHash) {
        try {
            List<StoredSnapshot> found = namedJdbc.query("""
                    SELECT payload::text AS payload, generated_at
                      FROM public.report_snapshot
                     WHERE company_id = :companyId
                       AND report_key = :reportKey
                       AND definition_version = :definitionVersion
                       AND period_start = :from
                       AND period_end = :to
                       AND scope_hash = :scopeHash
                       AND filter_hash = :filterHash
                     LIMIT 1
                    """,
                    identityParams(companyId, reportKey, definitionVersion, from, to, scopeHash, filterHash),
                    (rs, i) -> deserialize(rs.getString("payload"), rs.getTimestamp("generated_at")));
            return found.isEmpty() ? null : found.get(0);
        } catch (RuntimeException e) {
            // A snapshot is an optimisation and a guarantee, in that order for
            // failure handling: if it cannot be read, compute live.
            log.warn("Could not read snapshot for {}: {}", reportKey, e.getMessage());
            return null;
        }
    }

    /**
     * Stores a result for a closed window.
     *
     * <p>REQUIRES_NEW because the caller runs outside a transaction and this is
     * a write; ON CONFLICT DO NOTHING because two users can legitimately open
     * the same closed month at the same moment and the first one to land wins.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void store(int companyId,
                      String reportKey,
                      int definitionVersion,
                      LocalDate from,
                      LocalDate to,
                      String scopeHash,
                      String filterHash,
                      List<Map<String, Object>> rows,
                      Map<String, BigDecimal> totals,
                      String generatedBy) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("rows", rows);
            payload.put("totals", totals);

            MapSqlParameterSource params =
                    identityParams(companyId, reportKey, definitionVersion, from, to, scopeHash, filterHash)
                            .addValue("payload", objectMapper.writeValueAsString(payload))
                            .addValue("rowCount", rows.size())
                            .addValue("generatedBy", generatedBy);

            namedJdbc.update("""
                    INSERT INTO public.report_snapshot
                        (company_id, report_key, definition_version, period_start, period_end,
                         scope_hash, filter_hash, payload, row_count, generated_by)
                    VALUES (:companyId, :reportKey, :definitionVersion, :from, :to,
                            :scopeHash, :filterHash, CAST(:payload AS jsonb), :rowCount, :generatedBy)
                    ON CONFLICT DO NOTHING
                    """, params);
        } catch (Exception e) {
            log.warn("Could not store snapshot for {}: {}", reportKey, e.getMessage());
        }
    }

    /** Stable identity for the branch scope, so two scopes never share a snapshot. */
    public String scopeHash(ReportScope scope) {
        return Integer.toHexString(scope.branchIds().hashCode())
                + ":" + (scope.companyWide() ? "c" : "b");
    }

    private MapSqlParameterSource identityParams(int companyId,
                                                 String reportKey,
                                                 int definitionVersion,
                                                 LocalDate from,
                                                 LocalDate to,
                                                 String scopeHash,
                                                 String filterHash) {
        return new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("reportKey", reportKey)
                .addValue("definitionVersion", definitionVersion)
                .addValue("from", java.sql.Date.valueOf(from))
                .addValue("to", java.sql.Date.valueOf(to))
                .addValue("scopeHash", scopeHash)
                .addValue("filterHash", filterHash);
    }

    private StoredSnapshot deserialize(String payload, java.sql.Timestamp generatedAt) {
        try {
            Map<String, Object> parsed =
                    objectMapper.readValue(payload, new TypeReference<Map<String, Object>>() { });

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows =
                    (List<Map<String, Object>>) parsed.getOrDefault("rows", List.of());

            Map<String, BigDecimal> totals = new LinkedHashMap<>();
            Object rawTotals = parsed.get("totals");
            if (rawTotals instanceof Map<?, ?> map) {
                map.forEach((key, value) -> {
                    if (value instanceof Number number) {
                        totals.put(String.valueOf(key), new BigDecimal(number.toString()));
                    }
                });
            }

            return new StoredSnapshot(rows, totals,
                    generatedAt == null ? null : generatedAt.toInstant());
        } catch (Exception e) {
            log.warn("Unreadable snapshot payload, falling back to a live run: {}", e.getMessage());
            return null;
        }
    }
}
