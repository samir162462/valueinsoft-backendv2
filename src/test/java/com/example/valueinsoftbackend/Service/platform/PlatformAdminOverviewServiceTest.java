package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminAudit;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminDailyMetrics;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminReadModels;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingHealthSnapshotResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformMetricsStatusResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformOverviewMetricsSnapshot;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformOverviewResponse;
import com.example.valueinsoftbackend.Service.billing.BillingSchedulerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The platform operations dashboard, assembled from five sources.
 *
 * The shape most worth pinning is the branch on a missing metrics snapshot. When yesterday's
 * aggregation has not run, the service sets every amount to `ZERO` rather than leaving it
 * null — the difference between a dashboard reading "0" and one reading blank, and only one
 * of those tells an operator the pipeline is behind rather than the business is idle.
 *
 * That branch is also a near-duplicate of the main path: both set metrics status, alerts and
 * recent admin actions, and the null branch returns early. Editing one and forgetting the
 * other is the obvious failure, so both are asserted to populate the same fields.
 */
class PlatformAdminOverviewServiceTest {

    private static final String ACTOR = "platform.operator";
    private static final String CAPABILITY = "platform.admin.read";

    private DbPlatformAdminAudit dbPlatformAdminAudit;
    private DbPlatformAdminReadModels dbPlatformAdminReadModels;
    private DbPlatformAdminDailyMetrics dbPlatformAdminDailyMetrics;
    private PlatformAdminAlertService platformAdminAlertService;
    private BillingSchedulerService billingSchedulerService;
    private PlatformAdminMetricsService platformAdminMetricsService;
    private PlatformAuthorizationService platformAuthorizationService;
    private PlatformAdminOverviewService service;

    @BeforeEach
    void setUp() {
        dbPlatformAdminAudit = mock(DbPlatformAdminAudit.class);
        dbPlatformAdminReadModels = mock(DbPlatformAdminReadModels.class);
        dbPlatformAdminDailyMetrics = mock(DbPlatformAdminDailyMetrics.class);
        platformAdminAlertService = mock(PlatformAdminAlertService.class);
        billingSchedulerService = mock(BillingSchedulerService.class);
        platformAdminMetricsService = mock(PlatformAdminMetricsService.class);
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        service = new PlatformAdminOverviewService(
                dbPlatformAdminAudit, dbPlatformAdminReadModels, dbPlatformAdminDailyMetrics,
                platformAdminAlertService, billingSchedulerService, platformAdminMetricsService,
                platformAuthorizationService);

        when(dbPlatformAdminReadModels.getOverview()).thenReturn(new PlatformOverviewResponse());
        when(platformAdminMetricsService.getMetricsStatusSnapshot())
                .thenReturn(mock(PlatformMetricsStatusResponse.class));
        // Without this the overview stores a null billing snapshot and the "both branches
        // populate the same fields" assertions fail for a reason unrelated to the branch.
        when(billingSchedulerService.getBillingHealthSnapshot(any()))
                .thenReturn(mock(PlatformBillingHealthSnapshotResponse.class));
        when(platformAdminAlertService.getActiveAcknowledgedAlertKeysSnapshot()).thenReturn(Set.of());
        when(platformAdminAlertService.getRecentAdminActionsLimit()).thenReturn(10);
        when(dbPlatformAdminAudit.getRecentAuditEvents(anyInt())).thenReturn(new ArrayList<>());
    }

    /**
     * A real object, not a mock. {@code PlatformOverviewMetricsSnapshot} is a plain data class,
     * and stubbing it meant calling {@code when(...)} inside the {@code thenReturn(...)} of an
     * outer stubbing, which leaves Mockito mid-stub and fails with
     * {@code UnfinishedStubbingException}.
     *
     * <p>The metric date is left null deliberately: it is the field the "missing snapshot"
     * assertions read, and a present snapshot with a null date is a real row shape.
     */
    private PlatformOverviewMetricsSnapshot snapshot(BigDecimal sales, BigDecimal expense,
                                                     BigDecimal collected, BigDecimal net) {
        PlatformOverviewMetricsSnapshot snapshot = new PlatformOverviewMetricsSnapshot();
        snapshot.setTenantsRepresented(12);
        snapshot.setSalesAmount(sales);
        snapshot.setExpenseAmount(expense);
        snapshot.setCollectedAmount(collected);
        snapshot.setNetAmount(net);
        return snapshot;
    }

    // ── Authorization ─────────────────────────────────────────────────────────────────

    @Test
    void theOverviewDemandsTheAdminReadCapability() {
        service.getOverviewForAuthenticatedUser(ACTOR);

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, CAPABILITY);
    }

    @Test
    void aDeniedRequestGathersNothing() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));

        assertThrows(ApiException.class, () -> service.getOverviewForAuthenticatedUser(ACTOR));

        // The dashboard pulls from five sources; none of them should be touched by someone
        // who is not allowed to see the result.
        verify(dbPlatformAdminReadModels, never()).getOverview();
        verify(dbPlatformAdminDailyMetrics, never()).getLatestOverviewSnapshot();
        verify(billingSchedulerService, never()).getBillingHealthSnapshot(any());
        verify(dbPlatformAdminAudit, never()).getRecentAuditEvents(anyInt());
    }

    // ── A missing snapshot reads as zero, not as blank ────────────────────────────────

    @Test
    void aMissingSnapshotYieldsZeroesRatherThanNulls() {
        when(dbPlatformAdminDailyMetrics.getLatestOverviewSnapshot()).thenReturn(null);

        PlatformOverviewResponse overview = service.getOverviewForAuthenticatedUser(ACTOR);

        assertEquals(BigDecimal.ZERO, overview.getMetricsSalesAmount());
        assertEquals(BigDecimal.ZERO, overview.getMetricsExpenseAmount());
        assertEquals(BigDecimal.ZERO, overview.getMetricsCollectedAmount());
        assertEquals(BigDecimal.ZERO, overview.getMetricsNetAmount());
        assertEquals(0, overview.getMetricsTenantsRepresented());
    }

    @Test
    void aMissingSnapshotLeavesTheDateNullSoTheGapIsVisible() {
        when(dbPlatformAdminDailyMetrics.getLatestOverviewSnapshot()).thenReturn(null);

        PlatformOverviewResponse overview = service.getOverviewForAuthenticatedUser(ACTOR);

        // Amounts read zero, but the *date* stays null — that is what distinguishes "the
        // aggregation has not run" from "a day with no activity".
        assertNull(overview.getMetricsSnapshotDate());
    }

    // ── Both branches populate the same fields ────────────────────────────────────────

    @Test
    void theMissingSnapshotBranchStillSetsStatusAlertsAndRecentActions() {
        when(dbPlatformAdminDailyMetrics.getLatestOverviewSnapshot()).thenReturn(null);

        PlatformOverviewResponse overview = service.getOverviewForAuthenticatedUser(ACTOR);

        // This branch returns early and duplicates the tail of the main path, so it is the
        // one that gets forgotten when the main path changes.
        assertNotNull(overview.getMetricsStatus());
        assertNotNull(overview.getAlerts());
        assertNotNull(overview.getRecentAdminActions());
        assertNotNull(overview.getBillingHealthSnapshot());
    }

    @Test
    void thePresentSnapshotBranchSetsTheSameFields() {
        when(dbPlatformAdminDailyMetrics.getLatestOverviewSnapshot())
                .thenReturn(snapshot(BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE));

        PlatformOverviewResponse overview = service.getOverviewForAuthenticatedUser(ACTOR);

        assertNotNull(overview.getMetricsStatus());
        assertNotNull(overview.getAlerts());
        assertNotNull(overview.getRecentAdminActions());
        assertNotNull(overview.getBillingHealthSnapshot());
    }

    // ── Amounts from a present snapshot ───────────────────────────────────────────────

    @Test
    void amountsAreCarriedFromThePresentSnapshot() {
        when(dbPlatformAdminDailyMetrics.getLatestOverviewSnapshot())
                .thenReturn(snapshot(new BigDecimal("500"), new BigDecimal("120"),
                        new BigDecimal("450"), new BigDecimal("380")));

        PlatformOverviewResponse overview = service.getOverviewForAuthenticatedUser(ACTOR);

        assertEquals(new BigDecimal("500"), overview.getMetricsSalesAmount());
        assertEquals(new BigDecimal("120"), overview.getMetricsExpenseAmount());
        assertEquals(new BigDecimal("450"), overview.getMetricsCollectedAmount());
        assertEquals(new BigDecimal("380"), overview.getMetricsNetAmount());
        assertEquals(12, overview.getMetricsTenantsRepresented());
    }

    @Test
    void nullAmountsInsideAPresentSnapshotAreCoercedToZero() {
        when(dbPlatformAdminDailyMetrics.getLatestOverviewSnapshot())
                .thenReturn(snapshot(null, null, null, null));

        PlatformOverviewResponse overview = service.getOverviewForAuthenticatedUser(ACTOR);

        // A snapshot row can exist with null columns; the dashboard should not render blanks
        // for a day that was aggregated.
        assertEquals(BigDecimal.ZERO, overview.getMetricsSalesAmount());
        assertEquals(BigDecimal.ZERO, overview.getMetricsNetAmount());
    }

    // ── Alerts ────────────────────────────────────────────────────────────────────────

    @Test
    void acknowledgedAlertKeysAreConsultedWhenBuildingAlerts() {
        when(platformAdminAlertService.getActiveAcknowledgedAlertKeysSnapshot())
                .thenReturn(Set.of("metrics.stale"));

        service.getOverviewForAuthenticatedUser(ACTOR);

        // Acknowledged alerts are filtered out rather than re-raised on every poll, which is
        // what stops an operator's dashboard nagging about something they have already seen.
        verify(platformAdminAlertService).getActiveAcknowledgedAlertKeysSnapshot();
    }

    @Test
    void recentActionsUseTheConfiguredLimit() {
        when(platformAdminAlertService.getRecentAdminActionsLimit()).thenReturn(25);

        service.getOverviewForAuthenticatedUser(ACTOR);

        verify(dbPlatformAdminAudit).getRecentAuditEvents(25);
    }
}
