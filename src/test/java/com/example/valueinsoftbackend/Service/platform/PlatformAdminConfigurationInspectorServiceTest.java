package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanyTemplates;
import com.example.valueinsoftbackend.DatabaseRequests.DbConfigurationAdmin;
import com.example.valueinsoftbackend.DatabaseRequests.DbPackagePlans;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformCapabilities;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformModules;
import com.example.valueinsoftbackend.DatabaseRequests.DbRoleDefinitions;
import com.example.valueinsoftbackend.DatabaseRequests.DbRoleGrants;
import com.example.valueinsoftbackend.DatabaseRequests.DbTenants;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Configuration.EffectiveModuleConfig;
import com.example.valueinsoftbackend.Model.Configuration.TenantAdminPortalConfig;
import com.example.valueinsoftbackend.Service.EffectiveConfigurationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * This service exposes a tenant's entire effective configuration — modules, workflow flags,
 * role definitions, grants and per-user overrides — to platform staff.
 *
 * Its structure is worth protecting. Only `getConfigurationPortalForAuthenticatedUser`
 * performs the capability check; the other four methods are projections that call it and
 * return one slice of the result. That is a good arrangement — one guarded entry point rather
 * than five independent checks to keep in sync — but it is also quietly fragile. Any of the
 * four could be "optimised" to query its own repository directly, which would read as a
 * harmless simplification and would silently drop the only authorization check on that path.
 *
 * So the tests below assert the delegation itself rather than the data. A spy stands in for
 * the portal method, which keeps these focused on routing instead of requiring the whole
 * twelve-dependency configuration graph to be assembled.
 */
class PlatformAdminConfigurationInspectorServiceTest {

    private static final String ACTOR = "platform.operator";
    private static final int TENANT_ID = 1074;
    private static final Integer BRANCH_ID = 7;
    private static final String CAPABILITY = "platform.configuration.read";

    private PlatformAuthorizationService platformAuthorizationService;
    private PlatformAdminConfigurationInspectorService service;
    private TenantAdminPortalConfig portal;

    @BeforeEach
    void setUp() {
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        service = spy(new PlatformAdminConfigurationInspectorService(
                platformAuthorizationService,
                mock(DbCompany.class),
                mock(DbBranch.class),
                mock(DbTenants.class),
                mock(DbPackagePlans.class),
                mock(DbCompanyTemplates.class),
                mock(DbPlatformCapabilities.class),
                mock(DbPlatformModules.class),
                mock(DbRoleDefinitions.class),
                mock(DbRoleGrants.class),
                mock(DbConfigurationAdmin.class),
                mock(EffectiveConfigurationService.class)));

        portal = mock(TenantAdminPortalConfig.class);
        doReturn(portal).when(service)
                .getConfigurationPortalForAuthenticatedUser(anyString(), anyInt(), any());
    }

    // ── The single guarded entry point ────────────────────────────────────────────────

    @Test
    void thePortalMethodIsTheOneThatChecksTheCapability() {
        // Built without the spy stub so the real method body runs.
        PlatformAdminConfigurationInspectorService real = new PlatformAdminConfigurationInspectorService(
                platformAuthorizationService,
                mock(DbCompany.class), mock(DbBranch.class), mock(DbTenants.class),
                mock(DbPackagePlans.class), mock(DbCompanyTemplates.class),
                mock(DbPlatformCapabilities.class), mock(DbPlatformModules.class),
                mock(DbRoleDefinitions.class), mock(DbRoleGrants.class),
                mock(DbConfigurationAdmin.class), mock(EffectiveConfigurationService.class));

        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));

        assertThrows(ApiException.class,
                () -> real.getConfigurationPortalForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID));

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, CAPABILITY);
    }

    // ── Every projection routes through it ────────────────────────────────────────────

    @Test
    void modulesAreReadThroughTheGuardedPortal() {
        service.getModulesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        verify(service).getConfigurationPortalForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);
        verify(portal).getEffectiveModules();
    }

    @Test
    void workflowFlagsAreReadThroughTheGuardedPortal() {
        service.getWorkflowFlagsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        verify(service).getConfigurationPortalForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);
        verify(portal).getEffectiveWorkflowFlags();
    }

    @Test
    void assignmentsAreReadThroughTheGuardedPortal() {
        service.getAssignmentsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        verify(service).getConfigurationPortalForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);
        // Assignments is a composite of three slices rather than one.
        verify(portal).getRoleDefinitions();
        verify(portal).getRoleGrants();
        verify(portal).getRoleAssignments();
    }

    @Test
    void userOverridesAreReadThroughTheGuardedPortal() {
        service.getUserOverridesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        verify(service).getConfigurationPortalForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);
        verify(portal).getUserGrantOverrides();
    }

    // ── The caller's identity and scope survive the hop ───────────────────────────────

    @Test
    void theCallerAndScopeArePassedThroughUnchanged() {
        service.getModulesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);
        service.getWorkflowFlagsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);
        service.getAssignmentsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);
        service.getUserOverridesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        // Substituting the actor here would authorize the wrong person; substituting the
        // tenant would return another customer's configuration.
        verify(service, times(4))
                .getConfigurationPortalForAuthenticatedUser(eq(ACTOR), eq(TENANT_ID), eq(BRANCH_ID));
    }

    @Test
    void aCompanyWideRequestKeepsItsNullBranch() {
        service.getModulesForAuthenticatedUser(ACTOR, TENANT_ID, null);

        verify(service).getConfigurationPortalForAuthenticatedUser(ACTOR, TENANT_ID, null);
    }

    // ── A refused portal stops the projection ─────────────────────────────────────────

    @Test
    void aDeniedPortalCallMeansNoSliceIsReturned() {
        doThrowOnPortal();

        assertThrows(ApiException.class,
                () -> service.getModulesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID));

        verify(portal, never()).getEffectiveModules();
    }

    @Test
    void aDeniedPortalCallStopsTheAssignmentsComposite() {
        doThrowOnPortal();

        assertThrows(ApiException.class,
                () -> service.getAssignmentsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID));

        verify(portal, never()).getRoleDefinitions();
        verify(portal, never()).getRoleGrants();
        verify(portal, never()).getRoleAssignments();
    }

    @Test
    void theProjectionReturnsWhateverThePortalHeld() {
        ArrayList<EffectiveModuleConfig> modules = new ArrayList<>();
        when(portal.getEffectiveModules()).thenReturn(modules);

        assertSame(modules, service.getModulesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID));
    }

    private void doThrowOnPortal() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"))
                .when(service).getConfigurationPortalForAuthenticatedUser(anyString(), anyInt(), any());
    }
}
