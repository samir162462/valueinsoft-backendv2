package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranchSettings;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.BranchSettings.BranchSettingsBatchUpdateRequest;
import com.example.valueinsoftbackend.Service.branch.BranchSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Platform-level editing of a customer's branch settings.
 *
 * Two separations matter. Reading configuration and writing it use different capabilities
 * (`platform.configuration.read` vs `.write`), so an operator who may inspect a tenant's setup
 * cannot silently change it. And every tenant-scoped method re-checks that the branch actually
 * belongs to the tenant named in the request — the tenant and branch arrive as two independent
 * integers, so nothing about a mismatched pair is self-evidently wrong.
 *
 * Worth noting: this is the *fourth* implementation of that branch-scope check in the platform
 * services, and the second distinct mechanism — here a dedicated
 * `branchBelongsToTenant` query rather than loading the branch and comparing its owner. See the
 * duplicated-guard note in BACKEND_TEST_COVERAGE_PLAN.md.
 */
class PlatformAdminBranchSettingsServiceTest {

    private static final String ACTOR = "platform.operator";
    private static final int TENANT_ID = 1074;
    private static final int BRANCH_ID = 7;
    private static final String READ = "platform.configuration.read";
    private static final String WRITE = "platform.configuration.write";

    private DbBranchSettings dbBranchSettings;
    private BranchSettingsService branchSettingsService;
    private PlatformAuthorizationService platformAuthorizationService;
    private PlatformAdminBranchSettingsService service;

    @BeforeEach
    void setUp() {
        dbBranchSettings = mock(DbBranchSettings.class);
        branchSettingsService = mock(BranchSettingsService.class);
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        service = new PlatformAdminBranchSettingsService(
                dbBranchSettings, branchSettingsService, platformAuthorizationService);

        when(dbBranchSettings.branchBelongsToTenant(TENANT_ID, BRANCH_ID)).thenReturn(true);
    }

    private BranchSettingsBatchUpdateRequest request() {
        return mock(BranchSettingsBatchUpdateRequest.class);
    }

    private void denyCapability() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));
    }

    // ── Read and write are separate capabilities ──────────────────────────────────────

    @Test
    void listingDefinitionsRequiresOnlyTheReadCapability() {
        service.getDefinitionsForAuthenticatedUser(ACTOR);

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, READ);
    }

    @Test
    void readingBranchSettingsRequiresOnlyTheReadCapability() {
        service.getBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, READ);
    }

    @Test
    void savingBranchSettingsRequiresTheWriteCapability() {
        service.saveBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, request());

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, WRITE);
        // Inspecting a tenant's configuration and rewriting it are different powers; the
        // write path must not be satisfied by read permission.
        verify(platformAuthorizationService, never()).requirePlatformCapability(ACTOR, READ);
    }

    @Test
    void aDeniedWriteNeverReachesTheSettingsService() {
        denyCapability();

        assertThrows(ApiException.class,
                () -> service.saveBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, request()));

        verify(branchSettingsService, never())
                .saveBranchSettingsInternal(anyInt(), anyInt(), anyString(), any());
    }

    @Test
    void aDeniedReadNeverReachesTheBranchScopeLookup() {
        denyCapability();

        assertThrows(ApiException.class,
                () -> service.getBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID));

        verify(dbBranchSettings, never()).branchBelongsToTenant(anyInt(), anyInt());
    }

    // ── Branch scope ──────────────────────────────────────────────────────────────────

    @Test
    void refusesToReadSettingsForABranchOutsideTheTenant() {
        when(dbBranchSettings.branchBelongsToTenant(TENANT_ID, BRANCH_ID)).thenReturn(false);

        ApiException error = assertThrows(ApiException.class,
                () -> service.getBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID));

        assertEquals("BRANCH_SCOPE_INVALID", error.getCode());
        verify(branchSettingsService, never()).buildBundle(anyInt(), anyInt(), anyString());
    }

    @Test
    void refusesToWriteSettingsForABranchOutsideTheTenant() {
        when(dbBranchSettings.branchBelongsToTenant(TENANT_ID, BRANCH_ID)).thenReturn(false);

        ApiException error = assertThrows(ApiException.class,
                () -> service.saveBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, request()));

        assertEquals("BRANCH_SCOPE_INVALID", error.getCode());
        // The rejection has to happen before the write, not after — a mismatched pair that
        // saved first and complained second would have already edited another tenant.
        verify(branchSettingsService, never())
                .saveBranchSettingsInternal(anyInt(), anyInt(), anyString(), any());
    }

    @Test
    void checksTheScopeWithTheTenantAndBranchAsGiven() {
        service.getBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        verify(dbBranchSettings).branchBelongsToTenant(TENANT_ID, BRANCH_ID);
    }

    @Test
    void globalDefinitionsAreNotBranchScoped() {
        service.getDefinitionsForAuthenticatedUser(ACTOR);

        // Definitions describe the settings catalogue itself rather than any tenant's values,
        // so there is no pairing to validate here.
        verify(dbBranchSettings, never()).branchBelongsToTenant(anyInt(), anyInt());
        verify(dbBranchSettings).getDefinitions(true);
    }

    // ── Delegation ────────────────────────────────────────────────────────────────────

    @Test
    void readingBuildsTheBundleForTheRequestedBranch() {
        service.getBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID);

        verify(branchSettingsService).buildBundle(TENANT_ID, BRANCH_ID, "server");
    }

    @Test
    void savingAttributesTheChangeToTheOperatorAndReturnsTheFreshBundle() {
        BranchSettingsBatchUpdateRequest request = request();

        service.saveBranchSettingsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, request);

        // The operator's name is carried into the write so the change is attributable, and the
        // bundle is rebuilt afterwards rather than echoing what was sent.
        verify(branchSettingsService).saveBranchSettingsInternal(TENANT_ID, BRANCH_ID, ACTOR, request);
        verify(branchSettingsService).buildBundle(TENANT_ID, BRANCH_ID, "server");
    }
}
