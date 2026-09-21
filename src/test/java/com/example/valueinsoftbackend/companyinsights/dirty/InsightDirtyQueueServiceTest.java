package com.example.valueinsoftbackend.companyinsights.dirty;

import com.example.valueinsoftbackend.companyinsights.config.CompanyInsightProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Debounced dirty tracking for inventory insights.
 *
 * <p>This class is mostly SQL, and per §6 of the plan SQL wants integration coverage rather than
 * mocks — so these tests deliberately assert nothing about the statements themselves. What they do
 * cover is the handful of values the service computes before binding them, plus the one behavioural
 * promise in its contract: {@code enqueue} is called from stock-movement code and must never break
 * it, whatever the queue does.
 *
 * <p>The debounce is the interesting parameter. Repeated movements inside the window collapse onto
 * one unprocessed row and push {@code process_after} out again, so a busy product costs one row
 * rather than one per movement — and the recompute job only ever drains rows whose window has
 * elapsed. That also means the debounce is doing safety work, not just batching: see
 * {@link #aZeroDebounceIsPermittedAndNarrowsTheSafetyWindowToNothing}.
 */
class InsightDirtyQueueServiceTest {

    private static final long COMPANY_ID = 7L;
    private static final long PRODUCT_ID = 4400L;

    private NamedParameterJdbcTemplate jdbcTemplate;
    private CompanyInsightProperties properties;
    private InsightDirtyQueueService service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = Mockito.mock(NamedParameterJdbcTemplate.class);

        // A real properties object: a bare mock would report the debounce as 0, which is exactly
        // the value the tests below single out as significant.
        properties = new CompanyInsightProperties();

        service = new InsightDirtyQueueService(jdbcTemplate, properties);
    }

    // ---------------------------------------------------------------------
    // enqueue — the values it computes
    // ---------------------------------------------------------------------

    @Test
    void aMovementIsEnqueuedAgainstItsCompanyAndProduct() {
        service.enqueue(COMPANY_ID, PRODUCT_ID, "STOCK_ADJUSTMENT");

        SqlParameterSource params = capturedEnqueueParams();
        assertEquals(COMPANY_ID, params.getValue("companyId"));
        assertEquals(PRODUCT_ID, params.getValue("productId"));
        assertEquals("STOCK_ADJUSTMENT", params.getValue("reason"));
    }

    @Test
    void anAbsentReasonFallsBackToStockMovement() {
        // reason lands in a NOT NULL column and is the only clue an operator has about why a row
        // is dirty, so a null has to become something rather than failing the insert.
        service.enqueue(COMPANY_ID, PRODUCT_ID, null);

        assertEquals("STOCK_MOVEMENT", capturedEnqueueParams().getValue("reason"));
    }

    @Test
    void aCompanyWideMarkerIsAllowedWithNoProduct() {
        // productId is nullable — the conflict target is (company_id, product_id), so a null
        // product is its own marker rather than a malformed row.
        service.enqueue(COMPANY_ID, null, "BULK_IMPORT");

        assertNull(capturedEnqueueParams().getValue("productId"));
    }

    @Test
    void theConfiguredDebounceIsBoundAsTheDelay() {
        properties.setDirtyDebounceMinutes(25);

        service.enqueue(COMPANY_ID, PRODUCT_ID, "STOCK_MOVEMENT");

        assertEquals(25, capturedEnqueueParams().getValue("debounceMinutes"));
    }

    @Test
    void theDefaultDebounceIsTenMinutes() {
        service.enqueue(COMPANY_ID, PRODUCT_ID, "STOCK_MOVEMENT");

        assertEquals(10, capturedEnqueueParams().getValue("debounceMinutes"));
    }

    @Test
    void aNegativeConfiguredDebounceIsFlooredAtZero() {
        // make_interval(mins => -5) would put process_after in the past, making every row
        // instantly ready and defeating the debounce entirely.
        properties.setDirtyDebounceMinutes(-5);

        service.enqueue(COMPANY_ID, PRODUCT_ID, "STOCK_MOVEMENT");

        assertEquals(0, capturedEnqueueParams().getValue("debounceMinutes"));
    }

    @Test
    void aZeroDebounceIsPermittedAndNarrowsTheSafetyWindowToNothing() {
        // Recorded, not endorsed. The floor is zero, not one, and zero is a meaningfully different
        // setting rather than just "no batching".
        //
        // The debounce also protects a race. The recompute job calls readyCompanies(), recomputes,
        // then markCompanyProcessed(companyId) — and that UPDATE only marks rows whose
        // process_after has already elapsed. With a positive debounce, a movement arriving during
        // the recompute pushes process_after into the future, so the row is deliberately *not*
        // marked processed and the next run picks the change up. With a debounce of zero,
        // process_after is now(), the mark-processed sweeps it up, and the movement is silently
        // lost from the insight.
        //
        // Nothing in the configuration prevents zero, so this is worth either a floor of one or a
        // note on the property.
        properties.setDirtyDebounceMinutes(0);

        service.enqueue(COMPANY_ID, PRODUCT_ID, "STOCK_MOVEMENT");

        assertEquals(0, capturedEnqueueParams().getValue("debounceMinutes"));
    }

    // ---------------------------------------------------------------------
    // enqueue — the promise that it never breaks the caller
    // ---------------------------------------------------------------------

    @Test
    void aQueueFailureNeverPropagatesToTheStockMovementThatTriggeredIt() {
        // The whole point of the class comment: this is called from inventory write paths, so a
        // dirty-queue problem must degrade the insight rather than fail the sale or the
        // adjustment. Swallowing is correct here precisely because the queue is advisory —
        // the consequence is a stale insight, not lost stock.
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("queue unavailable"));

        assertDoesNotThrow(() -> service.enqueue(COMPANY_ID, PRODUCT_ID, "STOCK_MOVEMENT"));
    }

    @Test
    void onlyTheEnqueueSwallowsFailuresNotTheDrainingSide() {
        // readyCompanies and markCompanyProcessed run inside the scheduled job, where a failure
        // should surface and let the job retry rather than being hidden. Pinned so the swallow is
        // understood as specific to the write path rather than a house style.
        when(jdbcTemplate.queryForList(anyString(), any(SqlParameterSource.class), eq(Long.class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataAccessResourceFailureException.class,
                () -> service.readyCompanies());
    }

    // ---------------------------------------------------------------------
    // Draining
    // ---------------------------------------------------------------------

    @Test
    void readyCompaniesReturnsWhateverTheQueryFound() {
        List<Long> companies = List.of(7L, 11L);
        when(jdbcTemplate.queryForList(anyString(), any(SqlParameterSource.class), eq(Long.class)))
                .thenReturn(companies);

        assertSame(companies, service.readyCompanies());
    }

    @Test
    void markingProcessedIsScopedToTheCompanyAndReturnsTheRowCount() {
        // The count is returned rather than discarded, so the caller can tell a drained company
        // from one whose rows were bumped back into the future by a concurrent movement.
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class))).thenReturn(3);

        assertEquals(3, service.markCompanyProcessed(COMPANY_ID));

        ArgumentCaptor<SqlParameterSource> params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).update(anyString(), params.capture());
        assertEquals(COMPANY_ID, params.getValue().getValue("companyId"));
    }

    @Test
    void aCompanyWithNothingReadyMarksNoRows() {
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class))).thenReturn(0);

        assertEquals(0, service.markCompanyProcessed(COMPANY_ID));
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private SqlParameterSource capturedEnqueueParams() {
        ArgumentCaptor<SqlParameterSource> params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).update(anyString(), params.capture());
        return params.getValue();
    }
}
