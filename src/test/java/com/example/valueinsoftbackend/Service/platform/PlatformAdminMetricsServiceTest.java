package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminAudit;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminDailyMetrics;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminOperations;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Company;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Platform-wide metrics, read by three different audiences through three different
 * capabilities.
 *
 * The split is the point. Revenue trend is gated on `platform.billing.read` rather than the
 * generic `platform.admin.read`, so an operator who can see how many tenants are active
 * cannot necessarily see what they pay. Collapsing revenue onto the admin capability would be
 * a one-word change that widens financial visibility to everyone with an admin login.
 *
 * There is also a second, unauthenticated entry point to the same refresh logic —
 * `refreshDailyMetricsForSystemSchedule` — which is correct: it is invoked by
 * `PlatformAdminMetricsScheduler` under `@Scheduled`, where there is no principal to check.
 * The naming carries the distinction (`ForSystemSchedule` vs `ForAuthenticatedUser`), and the
 * tests below pin that only the authenticated route authorizes.
 */
class PlatformAdminMetricsServiceTest {

    private static final String ACTOR = "platform.operator";
    private static final int TENANT_ID = 1074;
    private static final String BILLING_READ = "platform.billing.read";
    private static final String ADMIN_READ = "platform.admin.read";
    private static final String ADMIN_WRITE = "platform.admin.write";

    private PlatformAuthorizationService platformAuthorizationService;
    private DbPlatformAdminDailyMetrics dbPlatformAdminDailyMetrics;
    private DbCompany dbCompany;
    private Environment environment;
    private PlatformAdminMetricsService service;

    @BeforeEach
    void setUp() {
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        dbPlatformAdminDailyMetrics = mock(DbPlatformAdminDailyMetrics.class);
        dbCompany = mock(DbCompany.class);
        environment = unconfiguredEnvironment();
        service = new PlatformAdminMetricsService(
                platformAuthorizationService,
                mock(DbPlatformAdminAudit.class),
                dbPlatformAdminDailyMetrics,
                mock(DbPlatformAdminOperations.class),
                dbCompany,
                mock(DbBranch.class),
                new ObjectMapper(),
                environment);

        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(company());
    }

    /**
     * An environment with nothing configured, which is what these tests want: they assert
     * authorization, not scheduler settings.
     *
     * <p>A bare {@code mock(Environment.class)} does not model that. Mockito returns null from
     * {@code getProperty(key, Integer.class, 1)}, and the service unboxes it inside
     * {@code Math.max}, so the whole call dies with an NPE before reaching anything the test
     * cares about. Returning each caller's own default is what an unpopulated environment
     * actually does.
     */
    private Environment unconfiguredEnvironment() {
        Environment env = mock(Environment.class);
        when(env.getProperty(anyString(), eq(Integer.class), anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        when(env.getProperty(anyString(), eq(Boolean.class), anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        when(env.getProperty(anyString(), anyString()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        return env;
    }

    private Company company() {
        return new Company(TENANT_ID, "ValueINSoft", Timestamp.valueOf("2026-01-01 00:00:00"),
                "pro", 2500, "EGP", "logo.png", new ArrayList<>());
    }

    private void denyEverything() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));
    }

    // ── Three surfaces, three capabilities ────────────────────────────────────────────

    @Test
    void revenueIsGatedOnBillingReadNotAdminRead() {
        service.getRevenueTrendForAuthenticatedUser(ACTOR, 30, null, null);

        // Knowing which tenants exist and knowing what they pay are different clearances.
        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, BILLING_READ);
        verify(platformAuthorizationService, never()).requirePlatformCapability(ACTOR, ADMIN_READ);
    }

    @Test
    void metricsStatusIsGatedOnAdminRead() {
        service.getMetricsStatusForAuthenticatedUser(ACTOR);

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, ADMIN_READ);
        verify(platformAuthorizationService, never()).requirePlatformCapability(ACTOR, BILLING_READ);
    }

    @Test
    void refreshingMetricsIsGatedOnAdminWriteNotAdminRead() {
        // Denying up front makes this deterministic: the capability is demanded before any of
        // the refresh body runs, so the assertion does not depend on how far an unstubbed
        // repository chain happens to get.
        denyEverything();

        assertThrows(ApiException.class,
                () -> service.refreshDailyMetricsForAuthenticatedUser(ACTOR, LocalDate.of(2026, 8, 30), null));

        // Triggering a recomputation is an action, not a query, even though what it produces
        // is a report.
        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, ADMIN_WRITE);
        verify(platformAuthorizationService, never()).requirePlatformCapability(ACTOR, ADMIN_READ);
    }

    // ── Denial short-circuits before any work ─────────────────────────────────────────

    @Test
    void aDeniedRevenueRequestNeverReachesTheMetricsRepository() {
        denyEverything();

        assertThrows(ApiException.class,
                () -> service.getRevenueTrendForAuthenticatedUser(ACTOR, 30, TENANT_ID, null));

        verify(dbPlatformAdminDailyMetrics, never()).getRevenueTrend(anyInt(), any(), any());
        verify(dbCompany, never()).getCompanyById(anyInt());
    }

    @Test
    void aDeniedStatusRequestIsRefused() {
        denyEverything();

        assertThrows(ApiException.class, () -> service.getMetricsStatusForAuthenticatedUser(ACTOR));
    }

    // ── Tenant scoping on revenue ─────────────────────────────────────────────────────

    @Test
    void aTenantScopedRevenueRequestValidatesThatTenantExists() {
        service.getRevenueTrendForAuthenticatedUser(ACTOR, 30, TENANT_ID, null);

        verify(dbCompany).getCompanyById(TENANT_ID);
        verify(dbPlatformAdminDailyMetrics).getRevenueTrend(30, TENANT_ID, null);
    }

    @Test
    void anUnknownTenantIsReportedRatherThanReturningAnEmptyTrend() {
        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(null);

        // An empty chart and a nonexistent tenant look identical to a caller; only one of
        // them is a mistake worth surfacing.
        assertEquals("COMPANY_NOT_FOUND", assertThrows(ApiException.class,
                () -> service.getRevenueTrendForAuthenticatedUser(ACTOR, 30, TENANT_ID, null))
                .getCode());

        verify(dbPlatformAdminDailyMetrics, never()).getRevenueTrend(anyInt(), any(), any());
    }

    @Test
    void aPlatformWideRevenueRequestSkipsTheTenantLookup() {
        service.getRevenueTrendForAuthenticatedUser(ACTOR, 90, null, "pro");

        verify(dbCompany, never()).getCompanyById(anyInt());
        verify(dbPlatformAdminDailyMetrics).getRevenueTrend(90, null, "pro");
    }

    @Test
    void theRequestedWindowAndPackageFilterReachTheRepository() {
        service.getRevenueTrendForAuthenticatedUser(ACTOR, 7, null, "basic");

        verify(dbPlatformAdminDailyMetrics).getRevenueTrend(7, null, "basic");
    }

    // ── The scheduled entry point ─────────────────────────────────────────────────────

    @Test
    void theScheduledRefreshPerformsNoCapabilityCheck() {
        try {
            service.refreshDailyMetricsForSystemSchedule(LocalDate.of(2026, 8, 30));
        } catch (RuntimeException ignored) {
            // The refresh body walks repositories that are not stubbed here. Whether it
            // completes or fails is beside the point — what matters is that it never asked
            // for a capability on the way.
        }

        // Invoked from PlatformAdminMetricsScheduler under @Scheduled, where there is no
        // authenticated principal to check. Confirmed by call-site rather than assumed.
        verify(platformAuthorizationService, never())
                .requirePlatformCapability(anyString(), anyString());
    }
}
