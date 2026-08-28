package com.example.valueinsoftbackend.reporting.engine;

import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the compiled report query, and nothing else.
 *
 * <h2>Why this is a separate bean</h2>
 * The read must happen in a {@code readOnly} transaction: it is the guard that
 * makes a report physically incapable of writing, and it is where
 * {@code SET LOCAL statement_timeout} takes effect.
 *
 * <p>But the engine also has to write an audit row for every execution. An
 * INSERT inside a read-only PostgreSQL transaction fails with SQLSTATE 25006 —
 * and crucially, once any statement in a PostgreSQL transaction fails, the
 * whole transaction is poisoned: every subsequent statement returns 25P02
 * "current transaction is aborted". So a swallowed audit failure does not stay
 * swallowed; it takes the next read down with it and the user gets a 500 on a
 * report that actually succeeded.
 *
 * <p>Splitting the read into its own bean means the transactional boundary
 * closes before the engine writes anything. The audit and the freshness lookup
 * then run on a clean, writable connection, and an audit failure can only ever
 * cost an audit row.
 */
@Component
public class ReportQueryExecutor {

    private final NamedParameterJdbcTemplate namedJdbc;
    private final JdbcTemplate jdbcTemplate;
    private final int statementTimeoutSeconds;

    public ReportQueryExecutor(NamedParameterJdbcTemplate namedJdbc,
                               JdbcTemplate jdbcTemplate,
                               @Value("${vls.reporting.query-timeout-seconds:20}") int statementTimeoutSeconds) {
        this.namedJdbc = namedJdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.statementTimeoutSeconds = Math.max(1, statementTimeoutSeconds);
    }

    /**
     * Executes the compiled statement and materializes the projection.
     *
     * <p>REQUIRES_NEW rather than REQUIRED so a report run inside an existing
     * write transaction (a scheduled job, a test) still gets its own read-only
     * boundary instead of silently inheriting a writable one.
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public List<Map<String, Object>> execute(ReportSqlCompiler.CompiledReport compiled) {
        // Bound the query at the database, not just in Java: a runaway plan
        // must not hold a connection that checkout also needs. SET LOCAL is
        // scoped to this transaction and reverts when it closes.
        jdbcTemplate.execute("SET LOCAL statement_timeout = " + (statementTimeoutSeconds * 1000));

        List<ReportField> projection = compiled.projection();
        return namedJdbc.query(compiled.sql(), compiled.parameters(), (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>(projection.size());
            for (ReportField field : projection) {
                row.put(field.fieldKey(), rs.getObject(field.fieldKey()));
            }
            return row;
        });
    }
}
