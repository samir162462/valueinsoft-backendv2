package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminOperations;
import com.example.valueinsoftbackend.DatabaseRequests.DbTenants;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformLifecycleActionResponse;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.PlatformLifecycleActionRequest;
import com.example.valueinsoftbackend.Model.Configuration.TenantConfig;
import com.example.valueinsoftbackend.Model.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Timestamp;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Suspending a tenant takes a customer offline. It is the most destructive thing a platform
 * operator can do from the admin surface, and it happens across tenant boundaries by design.
 *
 * The property worth protecting hardest is the audit trail. A suspend that changes nothing —
 * because the tenant was already suspended — still writes an audit entry, marked `rejected`
 * rather than `success`. That distinction is what separates "nobody tried" from "someone
 * tried and it was a no-op", and only one of those is a useful answer during an incident.
 *
 * Scope note: `suspendCompanyForAuthenticatedUser` is covered in full. For resume, lock and
 * unlock this asserts the capability each demands and nothing more, because their bodies were
 * not read line by line — claiming more would be guessing.
 */
class PlatformAdminLifecycleServiceTest {

    private static final String ACTOR_NAME = "platform.operator";
    private static final int TENANT_ID = 1074;
    private static final int BRANCH_ID = 7;
    private static final String COMPANY_CAPABILITY = "platform.company.lifecycle.write";
    private static final String BRANCH_CAPABILITY = "platform.branch.lifecycle.write";

    private PlatformAuthorizationService platformAuthorizationService;
    private DbTenants dbTenants;
    private DbCompany dbCompany;
    private DbBranch dbBranch;
    private DbPlatformAdminOperations dbPlatformAdminOperations;
    private PlatformAdminLifecycleService service;

    @BeforeEach
    void setUp() {
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        dbTenants = mock(DbTenants.class);
        dbCompany = mock(DbCompany.class);
        dbBranch = mock(DbBranch.class);
        dbPlatformAdminOperations = mock(DbPlatformAdminOperations.class);
        service = new PlatformAdminLifecycleService(
                platformAuthorizationService, dbTenants, dbCompany, dbBranch,
                dbPlatformAdminOperations, new ObjectMapper());

        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenReturn(actor());
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(tenant("active"));
        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(company());
    }

    private User actor() {
        return new User(9001, ACTOR_NAME, "password", "ops@example.test", "Platform", "Operator",
                "01000000000", "SupportAdmin", 1, 0, Timestamp.valueOf("2026-01-01 00:00:00"));
    }

    /**
     * A real object, not a mock. {@code TenantConfig} is a plain data class, and building one
     * with a mock meant calling {@code when(...)} inside the {@code thenReturn(...)} of an
     * outer stubbing — which leaves Mockito mid-stub and fails the whole class with
     * {@code UnfinishedStubbingException}.
     */
    private TenantConfig tenant(String status) {
        TenantConfig tenant = new TenantConfig();
        tenant.setTenantId(TENANT_ID);
        tenant.setStatus(status);
        return tenant;
    }

    private Company company() {
        return new Company(TENANT_ID, "ValueINSoft", Timestamp.valueOf("2026-01-01 00:00:00"),
                "pro", 2500, "EGP", "logo.png", new ArrayList<>());
    }

    private PlatformLifecycleActionRequest request(String reason, String note) {
        PlatformLifecycleActionRequest request = new PlatformLifecycleActionRequest();
        request.setReason(reason);
        request.setNote(note);
        return request;
    }

    /** The outcome recorded on the audit entry: "success" or "rejected". */
    private String auditedOutcome() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(dbPlatformAdminOperations).insertAuditLog(
                anyInt(), anyString(), anyString(), anyString(), anyInt(), any(), anyString(),
                anyString(), captor.capture(), any());
        return captor.getValue();
    }

    // ── Authorization ─────────────────────────────────────────────────────────────────

    @Test
    void suspendingACompanyDemandsTheCompanyLifecycleCapability() {
        service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("Non-payment", null));

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR_NAME, COMPANY_CAPABILITY);
    }

    @Test
    void resumingACompanyDemandsTheCompanyLifecycleCapability() {
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(tenant("suspended"));

        service.resumeCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("Paid", null));

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR_NAME, COMPANY_CAPABILITY);
    }

    @Test
    void lockingABranchDemandsTheSeparateBranchCapability() {
        try {
            service.lockBranchForAuthenticatedUser(ACTOR_NAME, BRANCH_ID, request("Fraud", null));
        } catch (RuntimeException ignored) {
            // Branch lookup is not stubbed; the capability check happens first, which is all
            // this test is about.
        }

        // Locking one branch and suspending an entire company are different powers, so they
        // are gated separately rather than sharing a single lifecycle capability.
        verify(platformAuthorizationService).requirePlatformCapability(ACTOR_NAME, BRANCH_CAPABILITY);
        verify(platformAuthorizationService, never())
                .requirePlatformCapability(ACTOR_NAME, COMPANY_CAPABILITY);
    }

    @Test
    void unlockingABranchDemandsTheSeparateBranchCapability() {
        try {
            service.unlockBranchForAuthenticatedUser(ACTOR_NAME, BRANCH_ID, request("Cleared", null));
        } catch (RuntimeException ignored) {
            // As above.
        }

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR_NAME, BRANCH_CAPABILITY);
    }

    // ── Suspending a live tenant ──────────────────────────────────────────────────────

    @Test
    void suspendingALiveTenantUpdatesStatusAndRecordsTheTransition() {
        PlatformLifecycleActionResponse response =
                service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("Non-payment", "60 days"));

        verify(dbPlatformAdminOperations).updateTenantStatus(TENANT_ID, "suspended");
        verify(dbPlatformAdminOperations).insertTenantLifecycleEvent(
                eq(TENANT_ID), eq("suspend"), eq("active"), eq("suspended"),
                eq("Non-payment"), eq("60 days"), eq(9001), eq(ACTOR_NAME), eq("platform_admin"));

        assertTrue(response.isChanged());
        assertEquals("active", response.getPreviousStatus());
        assertEquals("suspended", response.getNewStatus());
        assertEquals(ACTOR_NAME, response.getActorUserName());
    }

    @Test
    void aRealSuspensionIsAuditedAsSuccess() {
        service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("Non-payment", null));

        assertEquals("success", auditedOutcome());
    }

    // ── Suspending an already-suspended tenant ────────────────────────────────────────

    @Test
    void suspendingAnAlreadySuspendedTenantChangesNothing() {
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(tenant("suspended"));

        PlatformLifecycleActionResponse response =
                service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("Non-payment", null));

        assertFalse(response.isChanged());
        verify(dbPlatformAdminOperations, never()).updateTenantStatus(anyInt(), anyString());
        // any() throughout rather than anyString(): the note argument is null here, and
        // anyString() would not match it — the verification would pass without proving
        // anything.
        verify(dbPlatformAdminOperations, never()).insertTenantLifecycleEvent(
                anyInt(), any(), any(), any(), any(), any(), anyInt(), any(), any());
    }

    @Test
    void aNoOpSuspensionIsStillAuditedAsRejected() {
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(tenant("suspended"));

        service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("Non-payment", null));

        // The attempt is recorded even though nothing moved. Skipping the audit here would
        // make "nobody tried" and "someone tried and it did nothing" indistinguishable.
        assertEquals("rejected", auditedOutcome());
    }

    // ── Immutable and missing targets ─────────────────────────────────────────────────

    @Test
    void anArchivedTenantCannotBeSuspended() {
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(tenant("archived"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("Non-payment", null)));

        assertEquals("TENANT_STATUS_IMMUTABLE", error.getCode());
        verify(dbPlatformAdminOperations, never()).updateTenantStatus(anyInt(), anyString());
    }

    @Test
    void archivedIsMatchedRegardlessOfCasing() {
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(tenant("ARCHIVED"));

        // Status arrives from a stored column, so the terminal state must not be escapable by
        // casing alone.
        assertEquals("TENANT_STATUS_IMMUTABLE", assertThrows(ApiException.class,
                () -> service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("x", null)))
                .getCode());
    }

    @Test
    void aMissingTenantIsReportedRatherThanCreated() {
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(null);

        assertEquals("TENANT_NOT_FOUND", assertThrows(ApiException.class,
                () -> service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("x", null)))
                .getCode());
    }

    @Test
    void aMissingCompanyIsReported() {
        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(null);

        assertEquals("COMPANY_NOT_FOUND", assertThrows(ApiException.class,
                () -> service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("x", null)))
                .getCode());
    }

    @Test
    void anUnauthorizedOperatorNeverReachesTheTenantLookup() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));

        assertThrows(ApiException.class,
                () -> service.suspendCompanyForAuthenticatedUser(ACTOR_NAME, TENANT_ID, request("x", null)));

        verify(dbTenants, never()).getTenantById(anyInt());
        verify(dbPlatformAdminOperations, never()).insertAuditLog(
                anyInt(), any(), any(), any(), anyInt(), any(), any(), any(), any(), any());
    }
}
