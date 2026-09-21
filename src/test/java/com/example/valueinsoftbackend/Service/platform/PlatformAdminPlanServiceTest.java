package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbPackagePlans;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformModules;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.PlatformPlanUpdateRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Subscription plans are read by two audiences through the same service: prospective
 * customers browsing pricing, and platform staff administering the catalogue.
 *
 * `getPublicActivePlans` is deliberately unauthenticated — it backs the public pricing page —
 * and it is the only method here without a capability check. What keeps that safe is the
 * `activeOnly` flag it passes to the repository: `true` restricts the query to
 * `WHERE status = 'active'`, while the authenticated listing passes `false` and sees drafts,
 * retired plans and anything else in the table.
 *
 * Those two calls differ by one boolean. Flipping it would expose unreleased pricing to
 * anyone who loads the marketing site, and it would not fail, log, or look wrong — the
 * endpoint would simply return more rows than it should. That is what the first two tests
 * exist for.
 */
class PlatformAdminPlanServiceTest {

    private static final String ACTOR = "platform.operator";
    private static final String READ = "platform.configuration.read";
    private static final String WRITE = "platform.configuration.write";

    private PlatformAuthorizationService platformAuthorizationService;
    private DbPackagePlans dbPackagePlans;
    private DbPlatformModules dbPlatformModules;
    private PlatformAdminPlanService service;

    @BeforeEach
    void setUp() {
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        dbPackagePlans = mock(DbPackagePlans.class);
        dbPlatformModules = mock(DbPlatformModules.class);
        service = new PlatformAdminPlanService(
                platformAuthorizationService, dbPackagePlans, dbPlatformModules, new ObjectMapper());

        // An empty plan list is enough for these tests: buildPlanItem — the only thing that
        // touches dbPlatformModules — runs once per plan, so it never fires here. Stubbing
        // the module repository too would be scenery.
        when(dbPackagePlans.getAllPackagePlans(anyBoolean())).thenReturn(List.of());
    }

    // ── The public/private split ──────────────────────────────────────────────────────

    @Test
    void thePublicListingAsksForActivePlansOnly() {
        service.getPublicActivePlans();

        // true means "WHERE status = 'active'". This is the only thing standing between the
        // public pricing page and every draft plan in the table.
        verify(dbPackagePlans).getAllPackagePlans(true);
    }

    @Test
    void thePublicListingPerformsNoCapabilityCheck() {
        service.getPublicActivePlans();

        // Intentionally unauthenticated: prospective customers have no account yet.
        verify(platformAuthorizationService, never()).requirePlatformCapability(anyString(), anyString());
    }

    @Test
    void theAuthenticatedListingSeesEveryPlanRegardlessOfStatus() {
        service.getPlansForAuthenticatedUser(ACTOR);

        // false means no status filter — staff administering the catalogue need to see drafts
        // and retired plans, which is exactly why this path is gated and the public one is not.
        verify(dbPackagePlans).getAllPackagePlans(false);
    }

    @Test
    void theAuthenticatedListingDemandsTheReadCapability() {
        service.getPlansForAuthenticatedUser(ACTOR);

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, READ);
    }

    @Test
    void aDeniedListingNeverReachesTheRepository() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));

        assertThrows(ApiException.class, () -> service.getPlansForAuthenticatedUser(ACTOR));

        verify(dbPackagePlans, never()).getAllPackagePlans(anyBoolean());
    }

    // ── Editing the catalogue ─────────────────────────────────────────────────────────

    @Test
    void updatingAPlanDemandsTheWriteCapability() {
        when(dbPackagePlans.getPackagePlan("pro")).thenReturn(null);

        assertThrows(ApiException.class,
                () -> service.updatePlanForAuthenticatedUser(ACTOR, "pro", new PlatformPlanUpdateRequest()));

        // Reading the catalogue and rewriting it are separate powers.
        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, WRITE);
        verify(platformAuthorizationService, never()).requirePlatformCapability(ACTOR, READ);
    }

    @Test
    void updatingAnUnknownPlanIsReportedRatherThanCreated() {
        when(dbPackagePlans.getPackagePlan("ghost")).thenReturn(null);

        ApiException error = assertThrows(ApiException.class,
                () -> service.updatePlanForAuthenticatedUser(ACTOR, "ghost", new PlatformPlanUpdateRequest()));

        // An update that silently inserted would let a typo create a plan customers could buy.
        assertEquals("PACKAGE_PLAN_NOT_FOUND", error.getCode());
        verify(dbPackagePlans, never()).updatePackagePlan(any());
    }

    @Test
    void aDeniedUpdateNeverReachesThePlanLookup() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));

        assertThrows(ApiException.class,
                () -> service.updatePlanForAuthenticatedUser(ACTOR, "pro", new PlatformPlanUpdateRequest()));

        verify(dbPackagePlans, never()).getPackagePlan(anyString());
        verify(dbPackagePlans, never()).updatePackagePlan(any());
    }
}
