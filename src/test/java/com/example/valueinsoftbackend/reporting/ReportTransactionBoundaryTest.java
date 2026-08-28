package com.example.valueinsoftbackend.reporting;

import com.example.valueinsoftbackend.reporting.engine.ReportEngineService;
import com.example.valueinsoftbackend.reporting.engine.ReportQueryExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the transaction boundary that separates the report read from the
 * audit write.
 *
 * <h2>The bug this prevents from coming back</h2>
 * {@code run()} was originally annotated {@code @Transactional(readOnly = true)}
 * with the audit INSERT inlined. PostgreSQL rejects a write in a read-only
 * transaction (SQLSTATE 25006) — and once any statement in a transaction
 * fails, PostgreSQL aborts the whole transaction, so every statement after it
 * returns 25P02 "current transaction is aborted". The audit failure was caught
 * and logged as a warning, which looked safe, but the very next read
 * (the data-freshness lookup) then failed and the user got a 500 on a report
 * that had actually returned its rows correctly.
 *
 * <p>The failure mode is subtle enough that a reviewer would plausibly
 * "tidy up" by moving the annotation back, so it is asserted rather than
 * merely commented.
 */
class ReportTransactionBoundaryTest {

    @Test
    @DisplayName("the engine entry point must not own a transaction")
    void runIsNotTransactional() throws NoSuchMethodException {
        Method run = ReportEngineService.class.getMethod(
                "run", String.class, String.class, ReportEngineService.ReportRunCommand.class);

        assertNull(run.getAnnotation(Transactional.class),
                "ReportEngineService.run must NOT be @Transactional: the audit INSERT that "
                        + "follows the read would then run inside a read-only transaction, "
                        + "abort it, and turn a successful report into a 500.");
        assertNull(ReportEngineService.class.getAnnotation(Transactional.class),
                "ReportEngineService must not be class-level @Transactional either.");
    }

    @Test
    @DisplayName("the query executor owns a read-only transaction of its own")
    void executorIsReadOnlyAndIndependent() throws NoSuchMethodException {
        Method execute = ReportQueryExecutor.class.getMethod(
                "execute", com.example.valueinsoftbackend.reporting.engine
                        .ReportSqlCompiler.CompiledReport.class);

        Transactional transactional = execute.getAnnotation(Transactional.class);
        assertNotNull(transactional, "The report read must run in a transaction: "
                + "SET LOCAL statement_timeout has no effect without one.");
        assertTrue(transactional.readOnly(),
                "The read must be read-only — it is the guard that makes a report "
                        + "physically incapable of writing.");
        assertEquals(Propagation.REQUIRES_NEW, transactional.propagation(),
                "REQUIRES_NEW so a report run inside an existing write transaction still "
                        + "gets its own read-only boundary instead of inheriting a writable one.");
    }
}
