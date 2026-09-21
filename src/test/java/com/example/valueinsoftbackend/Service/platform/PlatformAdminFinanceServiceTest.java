package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminFinanceReadModels;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Company;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Platform operators can read any tenant's expenses and receipts. The tenant and the branch
 * arrive as two independent parameters, which is where the risk lives.
 *
 * `ensureBranchBelongsToTenant` is the guard: without it, a caller could pass tenant A's id
 * alongside a branch belonging to tenant B and receive B's financial records presented as A's.
 * The capability check would pass — the operator is genuinely allowed to read *some* tenant —
 * so nothing about the request would look wrong. That is the case these tests exist for.
 */
class PlatformAdminFinanceServiceTest {

    private static final String ACTOR = "platform.operator";
    private static final int TENANT_ID = 1074;
    private static final int OTHER_TENANT_ID = 2074;
    private static final int BRANCH_ID = 7;
    private static final String CAPABILITY = "platform.company.read";

    private DbCompany dbCompany;
    private DbBranch dbBranch;
    private DbPlatformAdminFinanceReadModels readModels;
    private PlatformAuthorizationService platformAuthorizationService;
    private PlatformAdminFinanceService service;

    @BeforeEach
    void setUp() {
        dbCompany = mock(DbCompany.class);
        dbBranch = mock(DbBranch.class);
        readModels = mock(DbPlatformAdminFinanceReadModels.class);
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        service = new PlatformAdminFinanceService(
                dbCompany, dbBranch, readModels, platformAuthorizationService);

        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(company());
        when(dbBranch.getBranchById(BRANCH_ID)).thenReturn(branch(TENANT_ID));
    }

    private Company company() {
        return new Company(TENANT_ID, "ValueINSoft", Timestamp.valueOf("2026-01-01 00:00:00"),
                "pro", 2500, "EGP", "logo.png", new ArrayList<>());
    }

    /**
     * A real object, not a mock. {@code Branch} is a plain data class, and stubbing it meant
     * calling {@code when(...)} inside the {@code thenReturn(...)} of an outer stubbing, which
     * leaves Mockito mid-stub and fails every test in the class with
     * {@code UnfinishedStubbingException}.
     */
    private Branch branch(int ownerTenantId) {
        return new Branch(BRANCH_ID, ownerTenantId, "Main Branch", "Cairo",
                Timestamp.valueOf("2026-01-01 00:00:00"));
    }

    /** The size argument that actually reached the read model. */
    private int forwardedSize() {
        ArgumentCaptor<Integer> captor = ArgumentCaptor.forClass(Integer.class);
        verify(readModels).getCompanyExpenses(anyInt(), any(), anyInt(), captor.capture());
        return captor.getValue();
    }

    private int forwardedPage() {
        ArgumentCaptor<Integer> captor = ArgumentCaptor.forClass(Integer.class);
        verify(readModels).getCompanyExpenses(anyInt(), any(), captor.capture(), anyInt());
        return captor.getValue();
    }

    // ── The cross-tenant guard ────────────────────────────────────────────────────────

    @Test
    void refusesABranchBelongingToAnotherTenant() {
        when(dbBranch.getBranchById(BRANCH_ID)).thenReturn(branch(OTHER_TENANT_ID));

        ApiException error = assertThrows(ApiException.class,
                () -> service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, 1, 20));

        // Pairing one tenant's id with another tenant's branch is the whole attack surface
        // here, and the capability check cannot catch it — the operator is allowed to read
        // tenants generally.
        assertEquals("BRANCH_SCOPE_INVALID", error.getCode());
        verify(readModels, never()).getCompanyExpenses(anyInt(), any(), anyInt(), anyInt());
    }

    @Test
    void refusesAMismatchedBranchOnClientReceiptsToo() {
        when(dbBranch.getBranchById(BRANCH_ID)).thenReturn(branch(OTHER_TENANT_ID));

        assertEquals("BRANCH_SCOPE_INVALID", assertThrows(ApiException.class,
                () -> service.getCompanyClientReceiptsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, 1, 20))
                .getCode());
    }

    @Test
    void refusesAMismatchedBranchOnSupplierReceiptsToo() {
        when(dbBranch.getBranchById(BRANCH_ID)).thenReturn(branch(OTHER_TENANT_ID));

        // Asserted on all three because the guard is copy-pasted into each method rather than
        // sitting in one shared entry point.
        assertEquals("BRANCH_SCOPE_INVALID", assertThrows(ApiException.class,
                () -> service.getCompanySupplierReceiptsForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, 1, 20))
                .getCode());
    }

    @Test
    void allowsABranchThatBelongsToTheRequestedTenant() {
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, 1, 20);

        verify(readModels).getCompanyExpenses(TENANT_ID, BRANCH_ID, 1, 20);
    }

    @Test
    void skipsTheBranchCheckForACompanyWideRequest() {
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, 1, 20);

        // A null branch means "the whole company", so there is no pairing to validate.
        verify(dbBranch, never()).getBranchById(anyInt());
        verify(readModels).getCompanyExpenses(eq(TENANT_ID), isNull(), anyInt(), anyInt());
    }

    // ── Authorization ─────────────────────────────────────────────────────────────────

    @Test
    void everyReadDemandsThePlatformCompanyReadCapability() {
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, 1, 20);
        service.getCompanyClientReceiptsForAuthenticatedUser(ACTOR, TENANT_ID, null, 1, 20);
        service.getCompanySupplierReceiptsForAuthenticatedUser(ACTOR, TENANT_ID, null, 1, 20);

        verify(platformAuthorizationService, times(3)).requirePlatformCapability(ACTOR, CAPABILITY);
    }

    @Test
    void anUnauthorizedOperatorNeverReachesTheCompanyLookup() {
        when(platformAuthorizationService.requirePlatformCapability(anyString(), anyString()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Denied"));

        assertThrows(ApiException.class,
                () -> service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, 1, 20));

        verify(dbCompany, never()).getCompanyById(anyInt());
        verify(readModels, never()).getCompanyExpenses(anyInt(), any(), anyInt(), anyInt());
    }

    @Test
    void aMissingCompanyIsReportedRatherThanQueried() {
        when(dbCompany.getCompanyById(TENANT_ID)).thenReturn(null);

        assertEquals("COMPANY_NOT_FOUND", assertThrows(ApiException.class,
                () -> service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, 1, 20))
                .getCode());
    }

    @Test
    void aMissingBranchPropagatesTheRepositoryError() {
        // getBranchById throws BRANCH_NOT_FOUND rather than returning null, so the scope check
        // does not need its own null guard — verified rather than assumed.
        when(dbBranch.getBranchById(BRANCH_ID))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "BRANCH_NOT_FOUND", "Branch was not found"));

        assertEquals("BRANCH_NOT_FOUND", assertThrows(ApiException.class,
                () -> service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, BRANCH_ID, 1, 20))
                .getCode());
    }

    // ── Paging bounds ─────────────────────────────────────────────────────────────────

    @Test
    void clampsANonPositivePageToTheFirstPage() {
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, 0, 20);
        assertEquals(1, forwardedPage());
    }

    @Test
    void clampsANegativePageToTheFirstPage() {
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, -5, 20);
        assertEquals(1, forwardedPage());
    }

    @Test
    void substitutesTheDefaultForANonPositiveSize() {
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, 1, 0);
        assertEquals(20, forwardedSize());
    }

    @Test
    void capsAnOversizedPageRequest() {
        // Without the cap, a single request could pull every financial record a tenant has.
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, 1, 100_000);
        assertEquals(200, forwardedSize());
    }

    @Test
    void leavesAReasonableSizeAlone() {
        service.getCompanyExpensesForAuthenticatedUser(ACTOR, TENANT_ID, null, 3, 50);

        assertEquals(3, forwardedPage());
        assertEquals(50, forwardedSize());
    }
}
