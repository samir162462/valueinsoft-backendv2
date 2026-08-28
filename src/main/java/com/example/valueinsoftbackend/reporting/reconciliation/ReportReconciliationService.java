package com.example.valueinsoftbackend.reporting.reconciliation;

import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Recomputes a report's headline figure from the general ledger and compares.
 *
 * <h2>What this is for</h2>
 * A dashboard number is only worth acting on if it agrees with the books.
 * Attaching a reconciliation rule to a report means the answer carries its own
 * proof: "net sales 1,284,300 — reconciled to GL". When it does not agree, the
 * variance is surfaced rather than buried, which is usually the first sign
 * that a posting adapter has stopped firing or an account mapping is missing.
 *
 * <h2>Failure is never fatal</h2>
 * Reconciliation is a second opinion, not the answer. If the rule is missing,
 * the measure is not on the report, or the GL query fails, the report still
 * returns its rows and the badge simply reads "not checked". A report that
 * 500s because its optional cross-check failed would be a bad trade.
 */
@Service
@Slf4j
public class ReportReconciliationService {

    private final NamedParameterJdbcTemplate namedJdbc;

    public ReportReconciliationService(NamedParameterJdbcTemplate namedJdbc) {
        this.namedJdbc = namedJdbc;
    }

    public enum Status { MATCHED, VARIANCE, NOT_APPLICABLE, ERROR }

    /**
     * @param reportTotal the figure the report produced
     * @param glTotal     the same figure recomputed from the ledger
     */
    public record Reconciliation(Status status,
                                 String ruleKey,
                                 String description,
                                 BigDecimal reportTotal,
                                 BigDecimal glTotal,
                                 BigDecimal difference) {

        public static Reconciliation notApplicable() {
            return new Reconciliation(Status.NOT_APPLICABLE, null, null, null, null, null);
        }

        public String statusName() {
            return status.name().toLowerCase();
        }
    }

    private record Rule(String ruleKey,
                        String description,
                        String basis,
                        String accountPredicate,
                        String measureKey,
                        boolean invertSign,
                        BigDecimal tolerance) {
    }

    /**
     * @param totals the report's computed totals, keyed by measure
     */
    public Reconciliation check(String reportKey,
                                String ruleKey,
                                ReportScope scope,
                                LocalDate from,
                                LocalDate to,
                                Map<String, BigDecimal> totals) {

        if (ruleKey == null || ruleKey.isBlank()) {
            return Reconciliation.notApplicable();
        }

        try {
            Rule rule = loadRule(ruleKey);
            if (rule == null) {
                return Reconciliation.notApplicable();
            }

            BigDecimal reportTotal = totals.get(rule.measureKey());
            if (reportTotal == null) {
                // The measure the rule compares was not selected in this run —
                // the user grouped differently or dropped the column. That is
                // not an error, there is simply nothing to compare.
                return Reconciliation.notApplicable();
            }

            BigDecimal glTotal = queryGlTotal(rule, scope, from, to);
            if (rule.invertSign()) {
                glTotal = glTotal.negate();
            }

            BigDecimal difference = reportTotal.subtract(glTotal);
            Status status = difference.abs().compareTo(rule.tolerance()) <= 0
                    ? Status.MATCHED
                    : Status.VARIANCE;

            recordResult(reportKey, rule, scope, from, to, reportTotal, glTotal, difference, status);

            return new Reconciliation(status, rule.ruleKey(), rule.description(),
                    reportTotal, glTotal, difference);

        } catch (RuntimeException e) {
            // Second opinion, not the answer: never fail the report over it.
            log.warn("GL reconciliation failed for {} rule {}: {}", reportKey, ruleKey, e.getMessage());
            return new Reconciliation(Status.ERROR, ruleKey, null, null, null, null);
        }
    }

    private Rule loadRule(String ruleKey) {
        List<Rule> rules = namedJdbc.query("""
                SELECT rule_key, description, basis, account_predicate,
                       measure_key, invert_sign, tolerance
                  FROM public.report_reconciliation_rule
                 WHERE rule_key = :ruleKey AND status = 'active'
                """,
                new MapSqlParameterSource("ruleKey", ruleKey),
                (rs, i) -> new Rule(
                        rs.getString("rule_key"),
                        rs.getString("description"),
                        rs.getString("basis"),
                        rs.getString("account_predicate"),
                        rs.getString("measure_key"),
                        rs.getBoolean("invert_sign"),
                        rs.getBigDecimal("tolerance")));
        return rules.isEmpty() ? null : rules.get(0);
    }

    /**
     * Sums the ledger the way the rule asks.
     *
     * <p>The account predicate is interpolated because it is a Flyway-owned SQL
     * fragment, exactly like a report definition's field expressions. Dates and
     * branch ids are bound.
     */
    private BigDecimal queryGlTotal(Rule rule, ReportScope scope, LocalDate from, LocalDate to) {
        String schema = TenantSqlIdentifiers.companySchema(scope.companyId());
        TenantSqlIdentifiers.requireIdentifier(schema, "tenantSchema");

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("branchIds", scope.branchIds())
                .addValue("dateTo", java.sql.Date.valueOf(to));

        StringBuilder sql = new StringBuilder()
                .append("SELECT COALESCE(SUM(g.natural_amount), 0) AS total FROM ")
                .append(schema).append(".rpt_gl_line g")
                .append(" WHERE g.entry_status = 'posted'")
                .append(" AND (").append(rule.accountPredicate()).append(")");

        // Company-level journals carry a NULL branch. A company-wide reader
        // must see them or the GL side is understated and every report shows a
        // permanent false variance.
        if (scope.companyWide()) {
            sql.append(" AND (g.branch_id IS NULL OR g.branch_id IN (:branchIds))");
        } else {
            sql.append(" AND g.branch_id IN (:branchIds)");
        }

        if ("period_movement".equals(rule.basis())) {
            sql.append(" AND g.gl_date >= :dateFrom AND g.gl_date <= :dateTo");
            params.addValue("dateFrom", java.sql.Date.valueOf(from));
        } else {
            // closing_balance: everything posted up to the end of the window.
            // Bounding this by the period instead would compare the CHANGE in
            // a balance against the balance itself.
            sql.append(" AND g.gl_date <= :dateTo");
        }

        BigDecimal total = namedJdbc.queryForObject(sql.toString(), params, BigDecimal.class);
        return total == null ? BigDecimal.ZERO : total;
    }

    private void recordResult(String reportKey,
                              Rule rule,
                              ReportScope scope,
                              LocalDate from,
                              LocalDate to,
                              BigDecimal reportTotal,
                              BigDecimal glTotal,
                              BigDecimal difference,
                              Status status) {
        try {
            // Bound as a literal cast to int[]: PgJDBC cannot infer a SQL type
            // for a Java array.
            StringBuilder literal = new StringBuilder("{");
            for (int i = 0; i < scope.branchIds().size(); i++) {
                if (i > 0) {
                    literal.append(',');
                }
                literal.append(scope.branchIds().get(i).intValue());
            }
            literal.append('}');

            namedJdbc.update("""
                    INSERT INTO public.report_reconciliation_result
                        (company_id, report_key, rule_key, period_start, period_end,
                         branch_scope, report_total, gl_total, difference, status)
                    VALUES (:companyId, :reportKey, :ruleKey, :from, :to,
                            CAST(:branchScope AS int[]), :reportTotal, :glTotal, :difference, :status)
                    """,
                    new MapSqlParameterSource()
                            .addValue("companyId", scope.companyId())
                            .addValue("reportKey", reportKey)
                            .addValue("ruleKey", rule.ruleKey())
                            .addValue("from", java.sql.Date.valueOf(from))
                            .addValue("to", java.sql.Date.valueOf(to))
                            .addValue("branchScope", literal.toString())
                            .addValue("reportTotal", reportTotal)
                            .addValue("glTotal", glTotal)
                            .addValue("difference", difference)
                            .addValue("status", status.name().toLowerCase()));
        } catch (RuntimeException e) {
            // History is useful, not essential. Losing a row must not cost the
            // user their reconciliation badge.
            log.warn("Could not record reconciliation result for {}: {}", reportKey, e.getMessage());
        }
    }
}
