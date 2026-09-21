package com.example.valueinsoftbackend.companyinsights.kpi;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.companyinsights.config.CompanyInsightProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Building the daily KPI snapshot a company's insights are derived from.
 *
 * <p>The aggregation itself is a fan-out — every branch for a date, then a company row rebuilt
 * from those branch rows — so the tests pin the shape of that fan-out, the trailing re-close
 * window, and the deliberate decision to let an inventory-snapshot failure through without losing
 * the KPI work.
 *
 * <p><b>What these tests cannot cover, and why it matters.</b> The class documents "one
 * transaction per (company, businessDate) unit: a failure for one company/date never rolls back
 * another", and {@code @Transactional} sits on {@code aggregateCompanyDate} to provide it. It does
 * not, on any production path — both wrappers call {@code aggregateCompanyDate} directly on
 * {@code this}, and with proxy-based transaction management (this application uses a bare
 * {@code @EnableTransactionManagement}, so proxy mode) a self-invocation never reaches the proxy.
 * Every real caller goes through a wrapper, so the annotation is inert. A unit test constructs the
 * service without a proxy at all and therefore cannot observe the difference; the finding is
 * recorded in BACKEND_TEST_COVERAGE_PLAN.md instead of being faked here.
 */
class CompanyKpiAggregationServiceTest {

    private static final int COMPANY_ID = 7;
    private static final LocalDate TARGET = LocalDate.of(2026, 9, 13);

    private DbBranch dbBranch;
    private BranchKpiSourceReader branchKpiSourceReader;
    private CompanyKpiRepository kpiRepository;
    private CompanyInventorySnapshotRepository inventorySnapshotRepository;
    private CompanyInsightProperties properties;
    private CompanyKpiAggregationService service;

    @BeforeEach
    void setUp() {
        dbBranch = Mockito.mock(DbBranch.class);
        branchKpiSourceReader = Mockito.mock(BranchKpiSourceReader.class);
        kpiRepository = Mockito.mock(CompanyKpiRepository.class);
        inventorySnapshotRepository = Mockito.mock(CompanyInventorySnapshotRepository.class);

        // Real properties: a bare mock reports the trailing window as 0, collapsing the very
        // behaviour several of these tests exist to check.
        properties = new CompanyInsightProperties();

        service = new CompanyKpiAggregationService(dbBranch, branchKpiSourceReader, kpiRepository,
                inventorySnapshotRepository, properties);

        when(dbBranch.getBranchByCompanyId(COMPANY_ID)).thenReturn(branches(3, 5));
    }

    // ---------------------------------------------------------------------
    // A single date
    // ---------------------------------------------------------------------

    @Test
    void everyBranchIsReadAndUpsertedForTheDate() {
        assertEquals(2, service.aggregateCompanyDate(COMPANY_ID, TARGET));

        verify(branchKpiSourceReader).read(COMPANY_ID, 3, TARGET);
        verify(branchKpiSourceReader).read(COMPANY_ID, 5, TARGET);
        verify(kpiRepository, times(2)).upsertBranchDaily(any());
    }

    @Test
    void theCompanyRowIsRebuiltOnlyAfterEveryBranchRowIsWritten() {
        // The company row is derived from the branch rows, so rebuilding it first — or midway —
        // would total a partially written set and report a company figure that never existed.
        InOrder order = inOrder(kpiRepository);

        service.aggregateCompanyDate(COMPANY_ID, TARGET);

        order.verify(kpiRepository, times(2)).upsertBranchDaily(any());
        order.verify(kpiRepository).rebuildCompanyDailyFromBranches(COMPANY_ID, TARGET);
    }

    @Test
    void theReturnedCountIsBranchRowsNotDates() {
        // Worth pinning because the wrappers sum it: aggregateWithTrailingWindow over 3 days at 2
        // branches returns 6, not 3. A caller reading it as "days processed" would be wrong.
        assertEquals(2, service.aggregateCompanyDate(COMPANY_ID, TARGET));
    }

    @Test
    void aCompanyWithNoBranchesStillRebuildsItsCompanyRow() {
        // Otherwise a company that closed its last branch would keep yesterday's company total
        // forever, with no branch rows left to contradict it.
        when(dbBranch.getBranchByCompanyId(COMPANY_ID)).thenReturn(new ArrayList<>());

        assertEquals(0, service.aggregateCompanyDate(COMPANY_ID, TARGET));

        verify(kpiRepository).rebuildCompanyDailyFromBranches(COMPANY_ID, TARGET);
        verify(kpiRepository, never()).upsertBranchDaily(any());
    }

    @Test
    void theInventorySnapshotIsRebuiltForTheSameDateWithTheConfiguredDeadStockWindow() {
        properties.setSnapshotDeadStockDays(45);

        service.aggregateCompanyDate(COMPANY_ID, TARGET);

        verify(inventorySnapshotRepository).rebuildSnapshot(COMPANY_ID, TARGET, 45);
    }

    @Test
    void aFailedInventorySnapshotDoesNotDiscardTheKpiWork() {
        // Deliberate and correct: the snapshot feeds the low-stock and dead-stock rules, but the
        // KPI rows feed everything else. Losing the whole date because one derived table could not
        // be rebuilt would be the worse trade — and the next run rebuilds it anyway.
        Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("snapshot failed"))
                .when(inventorySnapshotRepository).rebuildSnapshot(anyInt(), any(), anyInt());

        assertDoesNotThrow(() -> service.aggregateCompanyDate(COMPANY_ID, TARGET));

        verify(kpiRepository, times(2)).upsertBranchDaily(any());
        verify(kpiRepository).rebuildCompanyDailyFromBranches(COMPANY_ID, TARGET);
    }

    @Test
    void theSnapshotIsRebuiltAfterTheKpiRowsNotBefore() {
        // Ordering is what makes the swallow above safe: the KPI work is already done by the time
        // the snapshot can fail.
        InOrder order = inOrder(kpiRepository, inventorySnapshotRepository);

        service.aggregateCompanyDate(COMPANY_ID, TARGET);

        order.verify(kpiRepository).rebuildCompanyDailyFromBranches(COMPANY_ID, TARGET);
        order.verify(inventorySnapshotRepository).rebuildSnapshot(anyInt(), any(), anyInt());
    }

    // ---------------------------------------------------------------------
    // The trailing re-close window
    // ---------------------------------------------------------------------

    @Test
    void theTrailingWindowReClosesEachEarlierDateAndFinishesOnTheTarget() {
        // Late orders and returns land against past dates, so the daily job re-runs a window of
        // them. Oldest first, target last, so the most recent write is the day everyone is looking
        // at.
        properties.setTrailingRecloseDays(2);

        service.aggregateWithTrailingWindow(COMPANY_ID, TARGET);

        ArgumentCaptor<LocalDate> dates = ArgumentCaptor.forClass(LocalDate.class);
        verify(kpiRepository, times(3)).rebuildCompanyDailyFromBranches(eq((long) COMPANY_ID), dates.capture());
        assertEquals(List.of(TARGET.minusDays(2), TARGET.minusDays(1), TARGET), dates.getAllValues());
    }

    @Test
    void aZeroTrailingWindowProcessesTheTargetDateAlone() {
        properties.setTrailingRecloseDays(0);

        service.aggregateWithTrailingWindow(COMPANY_ID, TARGET);

        verify(kpiRepository, times(1)).rebuildCompanyDailyFromBranches(COMPANY_ID, TARGET);
    }

    @Test
    void aNegativeTrailingWindowIsFlooredRatherThanInvertingTheLoop() {
        // Math.max(0, ...) — without it a negative would make the for-loop's start below its
        // termination and skip the target date entirely, silently producing no snapshot at all.
        properties.setTrailingRecloseDays(-3);

        service.aggregateWithTrailingWindow(COMPANY_ID, TARGET);

        verify(kpiRepository, times(1)).rebuildCompanyDailyFromBranches(COMPANY_ID, TARGET);
    }

    @Test
    void theTrailingWindowSumsBranchRowsAcrossEveryDate() {
        properties.setTrailingRecloseDays(2);

        // Three dates at two branches.
        assertEquals(6, service.aggregateWithTrailingWindow(COMPANY_ID, TARGET));
    }

    // ---------------------------------------------------------------------
    // Backfill ranges
    // ---------------------------------------------------------------------

    @Test
    void aRangeIsInclusiveAtBothEndsAndWalksForwards() {
        service.aggregateCompanyRange(COMPANY_ID, TARGET.minusDays(2), TARGET);

        ArgumentCaptor<LocalDate> dates = ArgumentCaptor.forClass(LocalDate.class);
        verify(kpiRepository, times(3)).rebuildCompanyDailyFromBranches(eq((long) COMPANY_ID), dates.capture());
        assertEquals(List.of(TARGET.minusDays(2), TARGET.minusDays(1), TARGET), dates.getAllValues());
    }

    @Test
    void aSingleDayRangeProcessesThatDayOnce() {
        service.aggregateCompanyRange(COMPANY_ID, TARGET, TARGET);

        verify(kpiRepository, times(1)).rebuildCompanyDailyFromBranches(COMPANY_ID, TARGET);
    }

    @Test
    void anInvertedRangeProcessesNothingRatherThanLoopingForever() {
        // The cursor starts after the end, so the while loop never runs. Worth pinning because a
        // `!isBefore` slip here would run until the heat death of the backfill worker.
        assertEquals(0, service.aggregateCompanyRange(COMPANY_ID, TARGET, TARGET.minusDays(5)));

        verify(kpiRepository, never()).rebuildCompanyDailyFromBranches(anyLong(), any());
    }

    @Test
    void aRangeSumsBranchRowsAcrossEveryDateInIt() {
        assertEquals(10, service.aggregateCompanyRange(COMPANY_ID, TARGET.minusDays(4), TARGET));
    }

    @Test
    void branchesAreReResolvedForEveryDateInARange() {
        // Recorded as a cost rather than a defect. getBranchByCompanyId is called once per date,
        // so a 35-day backfill issues 35 identical branch lookups. That query is cached elsewhere
        // in the codebase (CacheConfig.BRANCHES_BY_COMPANY), so this is likely cheap — but the
        // dependency on that cache is implicit, and CompanyInsightQueryService runs exactly this
        // 35-day range synchronously inside a user request.
        service.aggregateCompanyRange(COMPANY_ID, TARGET.minusDays(4), TARGET);

        verify(dbBranch, times(5)).getBranchByCompanyId(COMPANY_ID);
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private List<Branch> branches(int... branchIds) {
        List<Branch> branches = new ArrayList<>();
        for (int branchId : branchIds) {
            branches.add(new Branch(branchId, COMPANY_ID, "Branch " + branchId, "Cairo",
                    Timestamp.valueOf("2026-01-01 00:00:00")));
        }
        return branches;
    }
}
