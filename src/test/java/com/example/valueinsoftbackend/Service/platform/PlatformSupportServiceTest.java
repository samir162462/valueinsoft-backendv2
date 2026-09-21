package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminOperations;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformSupportNotes;
import com.example.valueinsoftbackend.DatabaseRequests.DbTenants;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformSupportNoteItem;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.CreatePlatformSupportNoteRequest;
import com.example.valueinsoftbackend.Model.Configuration.TenantConfig;
import com.example.valueinsoftbackend.Model.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.sql.Timestamp;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Support notes are written by platform staff against a customer's tenant, so two things are
 * being controlled: who may write one, and which tenant it lands on.
 *
 * `visibility` deserves particular attention. The allowed values are `internal` and
 * `restricted` — both are staff-facing, and the allow-list is what keeps an unrecognised
 * value from being stored verbatim. If validation ever failed open, a note written on the
 * assumption it was internal could be persisted under a visibility nothing downstream knows
 * how to restrict.
 *
 * Note also that this contains a third copy of the "does this branch belong to this tenant"
 * check, with its own error code (`SUPPORT_NOTE_BRANCH_SCOPE_INVALID`) distinct from
 * `PlatformAdminFinanceService`'s `BRANCH_SCOPE_INVALID`. See the plan's note on duplicated
 * tenant guards.
 */
class PlatformSupportServiceTest {

    private static final String ACTOR = "platform.support";
    private static final int TENANT_ID = 1074;
    private static final int OTHER_TENANT_ID = 2074;
    private static final int BRANCH_ID = 7;
    private static final String READ = "platform.support.read";
    private static final String WRITE = "platform.support.write";

    private PlatformAuthorizationService platformAuthorizationService;
    private DbPlatformSupportNotes dbPlatformSupportNotes;
    private DbPlatformAdminOperations dbPlatformAdminOperations;
    private DbTenants dbTenants;
    private DbCompany dbCompany;
    private DbBranch dbBranch;
    private PlatformSupportService service;

    @BeforeEach
    void setUp() {
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        dbPlatformSupportNotes = mock(DbPlatformSupportNotes.class);
        dbPlatformAdminOperations = mock(DbPlatformAdminOperations.class);
        dbTenants = mock(DbTenants.class);
        dbCompany = mock(DbCompany.class);
        dbBranch = mock(DbBranch.class);
        service = new PlatformSupportService(platformAuthorizationService, dbPlatformSupportNotes,
                dbPlatformAdminOperations, dbTenants, dbCompany, dbBranch, new ObjectMapper());

        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenReturn(actor());
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(tenant());
        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(company());
        when(dbBranch.getBranchById(BRANCH_ID)).thenReturn(branch(TENANT_ID));
        when(dbPlatformSupportNotes.createSupportNote(
                anyInt(), any(), anyString(), anyString(), anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(noteItem());
    }

    private User actor() {
        return new User(9001, ACTOR, "password", "support@example.test", "Platform", "Support",
                "01000000000", "SupportAdmin", 1, 0, Timestamp.valueOf("2026-01-01 00:00:00"));
    }

    /**
     * Real objects rather than mocks. Both {@code TenantConfig} and {@code Branch} are plain
     * data classes, and stubbing them meant calling {@code when(...)} inside the
     * {@code thenReturn(...)} of an outer stubbing, which leaves Mockito mid-stub and fails
     * every test in the class with {@code UnfinishedStubbingException}.
     */
    private TenantConfig tenant() {
        TenantConfig tenant = new TenantConfig();
        tenant.setTenantId(TENANT_ID);
        tenant.setStatus("active");
        return tenant;
    }

    private Company company() {
        return new Company(TENANT_ID, "ValueINSoft", Timestamp.valueOf("2026-01-01 00:00:00"),
                "pro", 2500, "EGP", "logo.png", new ArrayList<>());
    }

    private Branch branch(int ownerTenantId) {
        return new Branch(BRANCH_ID, ownerTenantId, "Main Branch", "Cairo",
                Timestamp.valueOf("2026-01-01 00:00:00"));
    }

    private PlatformSupportNoteItem noteItem() {
        return mock(PlatformSupportNoteItem.class);
    }

    private CreatePlatformSupportNoteRequest request(String noteType, String visibility, Integer branchId) {
        CreatePlatformSupportNoteRequest request = new CreatePlatformSupportNoteRequest();
        request.setTenantId(TENANT_ID);
        request.setBranchId(branchId);
        request.setNoteType(noteType);
        request.setVisibility(visibility);
        request.setSubject("Subject");
        request.setBody("Body");
        return request;
    }

    /** The visibility that actually reached the write. */
    private String storedVisibility() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(dbPlatformSupportNotes).createSupportNote(
                anyInt(), any(), anyString(), anyString(), anyString(), captor.capture(), anyInt(), anyString());
        return captor.getValue();
    }

    private String storedNoteType() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(dbPlatformSupportNotes).createSupportNote(
                anyInt(), any(), captor.capture(), anyString(), anyString(), anyString(), anyInt(), anyString());
        return captor.getValue();
    }

    // ── Read and write are separate powers ────────────────────────────────────────────

    @Test
    void creatingANoteDemandsTheWriteCapability() {
        service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", null));

        verify(platformAuthorizationService).requirePlatformCapability(ACTOR, WRITE);
        // Reading support history and writing to a customer's record are different powers.
        verify(platformAuthorizationService, never()).requirePlatformCapability(ACTOR, READ);
    }

    @Test
    void anUnauthorizedActorNeverReachesTheTenantLookup() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));

        assertThrows(ApiException.class,
                () -> service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", null)));

        verify(dbTenants, never()).getTenantById(anyInt());
        verify(dbPlatformSupportNotes, never()).createSupportNote(
                anyInt(), any(), any(), any(), any(), any(), anyInt(), any());
    }

    // ── Cross-tenant guard ────────────────────────────────────────────────────────────

    @Test
    void refusesABranchBelongingToAnotherTenant() {
        when(dbBranch.getBranchById(BRANCH_ID)).thenReturn(branch(OTHER_TENANT_ID));

        ApiException error = assertThrows(ApiException.class,
                () -> service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", BRANCH_ID)));

        assertEquals("SUPPORT_NOTE_BRANCH_SCOPE_INVALID", error.getCode());
        verify(dbPlatformSupportNotes, never()).createSupportNote(
                anyInt(), any(), any(), any(), any(), any(), anyInt(), any());
    }

    @Test
    void acceptsABranchThatBelongsToTheTenant() {
        service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", BRANCH_ID));

        verify(dbPlatformSupportNotes).createSupportNote(
                eq(TENANT_ID), eq(BRANCH_ID), anyString(), anyString(), anyString(), anyString(),
                anyInt(), anyString());
    }

    @Test
    void aTenantWideNoteSkipsTheBranchCheckEntirely() {
        service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", null));

        verify(dbBranch, never()).getBranchById(anyInt());
        verify(dbPlatformSupportNotes).createSupportNote(
                eq(TENANT_ID), isNull(), anyString(), anyString(), anyString(), anyString(),
                anyInt(), anyString());
    }

    @Test
    void aMissingTenantIsReported() {
        when(dbTenants.getTenantById(TENANT_ID)).thenReturn(null);

        assertEquals("TENANT_NOT_FOUND", assertThrows(ApiException.class,
                () -> service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", null)))
                .getCode());
    }

    @Test
    void aTenantWithoutACompanyIsReported() {
        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(null);

        assertEquals("COMPANY_NOT_FOUND", assertThrows(ApiException.class,
                () -> service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", null)))
                .getCode());
    }

    // ── Allow-listed enumerations ─────────────────────────────────────────────────────

    @Test
    void refusesAnUnrecognisedNoteType() {
        assertEquals("SUPPORT_NOTE_TYPE_INVALID", assertThrows(ApiException.class,
                () -> service.createNoteForAuthenticatedUser(ACTOR, request("escalation", "internal", null)))
                .getCode());
    }

    @Test
    void refusesAnUnrecognisedVisibility() {
        // Deny-by-default matters most here: an unknown visibility stored verbatim would be a
        // value nothing downstream knows how to restrict.
        assertEquals("SUPPORT_NOTE_VISIBILITY_INVALID", assertThrows(ApiException.class,
                () -> service.createNoteForAuthenticatedUser(ACTOR, request("support", "public", null)))
                .getCode());
    }

    @Test
    void acceptsEveryAllowedNoteType() {
        for (String noteType : new String[]{"support", "billing", "risk", "ops", "follow_up"}) {
            // The captors below verify a single invocation, so the recorded calls are cleared
            // between iterations rather than rebuilding the whole fixture.
            clearInvocations(dbPlatformSupportNotes);
            service.createNoteForAuthenticatedUser(ACTOR, request(noteType, "internal", null));
            assertEquals(noteType, storedNoteType());
        }
    }

    @Test
    void acceptsBothAllowedVisibilities() {
        service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", null));
        assertEquals("internal", storedVisibility());

        clearInvocations(dbPlatformSupportNotes);
        service.createNoteForAuthenticatedUser(ACTOR, request("support", "restricted", null));
        assertEquals("restricted", storedVisibility());
    }

    @Test
    void normalisesCasingAndPaddingBeforeValidating() {
        // Values arrive from a UI form, so "Internal" must not be rejected as unknown — nor
        // stored with its original casing, which would make downstream comparisons brittle.
        service.createNoteForAuthenticatedUser(ACTOR, request("  Support  ", "  INTERNAL  ", null));

        assertEquals("support", storedNoteType());
        assertEquals("internal", storedVisibility());
    }

    // ── Audit ─────────────────────────────────────────────────────────────────────────

    @Test
    void recordsTheNoteCreationAgainstTheActor() {
        service.createNoteForAuthenticatedUser(ACTOR, request("support", "internal", null));

        // A note written on a customer's record has to be traceable to the member of staff
        // who wrote it.
        verify(dbPlatformAdminOperations).insertAuditLog(
                eq(9001), eq(ACTOR), eq(WRITE), eq("platform.support.note.create"),
                eq(TENANT_ID), isNull(), anyString(), anyString(), eq("success"), isNull());
    }
}
