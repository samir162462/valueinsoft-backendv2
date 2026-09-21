package com.example.valueinsoftbackend.customerbehavior.security;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.ai.service.AiSecurityContext;
import com.example.valueinsoftbackend.ai.service.AiSecurityContextResolver;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.security.Principal;
import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Customer behaviour analytics joins client records with sales history, so the feature
 * capability alone is not enough to see it — the caller has to be allowed to read *both*
 * underlying sources as well.
 *
 * That is the property most worth holding still. `customer.behavior.view` on its own reads
 * like sufficient permission, and a well-meaning simplification that dropped the two source
 * checks would hand a user an aggregated view of data they cannot open directly. Nothing
 * would fail; the feature would just start answering questions it should refuse.
 */
class CustomerBehaviorSecurityServiceTest {

    private static final long COMPANY_ID = 11L;
    private static final String USERNAME = "analyst.one";

    private AiSecurityContextResolver securityContextResolver;
    private AuthorizationService authorizationService;
    private CustomerBehaviorSecurityService service;

    private final Principal principal = () -> USERNAME;

    @BeforeEach
    void setUp() {
        securityContextResolver = mock(AiSecurityContextResolver.class);
        authorizationService = mock(AuthorizationService.class);
        service = new CustomerBehaviorSecurityService(securityContextResolver, authorizationService);
    }

    private AiSecurityContext context(Long defaultBranchId, Long... allowedBranchIds) {
        // Built by insertion rather than from Set.of(...), whose iteration order is
        // deliberately unspecified. The service derives both the returned branch list and the
        // "first allowed branch" fallback from this set, so an arbitrary order would make
        // those assertions flaky rather than wrong.
        LinkedHashSet<Long> allowed = new LinkedHashSet<>();
        for (Long branchId : allowedBranchIds) {
            allowed.add(branchId);
        }
        return new AiSecurityContext(COMPANY_ID, 501L, USERNAME, "ANALYST", defaultBranchId, allowed);
    }

    private CustomerBehaviorFilter filter(List<Integer> branchIds) {
        return new CustomerBehaviorFilter(branchIds, null, null, null, null, null, null, null, null, null);
    }

    private void deny(int branchId, String capability) {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "Denied"))
                .when(authorizationService)
                .assertAuthenticatedCapability(USERNAME, (int) COMPANY_ID, branchId, capability);
    }

    // ── View demands the feature *and* both data sources ──────────────────────────────

    @Test
    void viewingDemandsTheFeatureAndBothUnderlyingSources() {
        service.authorizeView(context(7L, 7L), filter(List.of(7)));

        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, CustomerBehaviorSecurityService.VIEW);
        // The analytics are derived from client records and sales history, so permission to
        // read each is required in its own right.
        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, "clients.account.read");
        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, "pos.sale.read");
    }

    @Test
    void viewingIsRefusedWithoutClientReadEvenWhenTheFeatureIsGranted() {
        deny(7, "clients.account.read");

        assertThrows(ApiException.class, () -> service.authorizeView(context(7L, 7L), filter(List.of(7))));
    }

    @Test
    void viewingIsRefusedWithoutSalesReadEvenWhenTheFeatureIsGranted() {
        deny(7, "pos.sale.read");

        assertThrows(ApiException.class, () -> service.authorizeView(context(7L, 7L), filter(List.of(7))));
    }

    // ── AI layers on top of view ──────────────────────────────────────────────────────

    @Test
    void aiAccessRequiresEverythingViewRequiresPlusTheAiCapability() {
        service.authorizeAi(context(7L, 7L), filter(List.of(7)));

        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, CustomerBehaviorSecurityService.VIEW);
        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, "clients.account.read");
        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, "pos.sale.read");
        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, CustomerBehaviorSecurityService.AI);
    }

    @Test
    void aiAccessIsRefusedWhenTheUnderlyingViewIsRefused() {
        deny(7, CustomerBehaviorSecurityService.VIEW);

        assertThrows(ApiException.class, () -> service.authorizeAi(context(7L, 7L), filter(List.of(7))));

        // View is evaluated first, so the AI capability is never even consulted.
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq(CustomerBehaviorSecurityService.AI));
    }

    // ── Branch scoping ────────────────────────────────────────────────────────────────

    @Test
    void everyRequestedBranchIsValidatedAndChecked() {
        service.authorizeView(context(7L, 7L, 8L), filter(List.of(7, 8)));

        verify(securityContextResolver).validateBranchAccess(any(), eq(7L));
        verify(securityContextResolver).validateBranchAccess(any(), eq(8L));
        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 8, CustomerBehaviorSecurityService.VIEW);
    }

    @Test
    void aBranchTheUserCannotSeeIsRejectedEvenAlongsideOneTheyCan() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "BRANCH_ACCESS_DENIED", "Denied"))
                .when(securityContextResolver).validateBranchAccess(any(), eq(99L));

        // Smuggling an unauthorized branch into a list of authorized ones must not widen the
        // query — each entry is validated on its own.
        assertThrows(ApiException.class,
                () -> service.authorizeView(context(7L, 7L), filter(List.of(7, 99))));
    }

    @Test
    void anEmptyFilterFallsBackToEveryBranchTheUserIsAllowed() {
        var requestContext = service.authorizeView(context(7L, 7L, 8L), filter(null));

        assertEquals(List.of(7, 8), requestContext.branchIds());
    }

    @Test
    void anEmptyBranchListIsTreatedTheSameAsNoFilter() {
        var requestContext = service.authorizeView(context(7L, 7L), filter(List.of()));

        assertEquals(List.of(7), requestContext.branchIds());
    }

    @Test
    void duplicateBranchIdsAreCollapsed() {
        var requestContext = service.authorizeView(context(7L, 7L), filter(List.of(7, 7, 7)));

        // A LinkedHashSet backs the normalization, so repeats do not multiply the capability
        // checks or the downstream query.
        assertEquals(List.of(7), requestContext.branchIds());
    }

    @Test
    void rejectsANonPositiveBranchId() {
        ApiException error = assertThrows(ApiException.class,
                () -> service.authorizeView(context(7L, 7L), filter(List.of(0))));

        assertEquals("CUSTOMER_BEHAVIOR_INVALID_BRANCH", error.getCode());
    }

    @Test
    void rejectsAUserWithNoAuthorizedBranches() {
        ApiException error = assertThrows(ApiException.class,
                () -> service.authorizeView(context(null), filter(null)));

        // Falling through with an empty branch list would produce an unscoped query across
        // the whole company.
        assertEquals("CUSTOMER_BEHAVIOR_BRANCH_REQUIRED", error.getCode());
    }

    // ── Configuration ─────────────────────────────────────────────────────────────────

    @Test
    void readingConfigurationIsCheckedAgainstTheDefaultBranch() {
        when(securityContextResolver.resolve(principal)).thenReturn(context(7L, 7L, 8L));

        service.authorizeConfigRead(principal);

        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 7, CustomerBehaviorSecurityService.VIEW);
    }

    @Test
    void readingConfigurationFallsBackToAnAllowedBranchWhenThereIsNoDefault() {
        when(securityContextResolver.resolve(principal)).thenReturn(context(null, 8L));

        service.authorizeConfigRead(principal);

        verify(authorizationService).assertAuthenticatedCapability(
                USERNAME, (int) COMPANY_ID, 8, CustomerBehaviorSecurityService.VIEW);
    }

    @Test
    void writingConfigurationIsCompanyWideNotBranchScoped() {
        when(securityContextResolver.resolve(principal)).thenReturn(context(7L, 7L));

        service.authorizeConfigWrite(principal);

        // Configuration applies to the whole company, so the capability is demanded without a
        // branch rather than against whichever branch the caller happens to default to.
        verify(authorizationService).assertAuthenticatedCapability(
                eq(USERNAME), eq((int) COMPANY_ID), isNull(),
                eq(CustomerBehaviorSecurityService.CONFIGURE));
    }

    @Test
    void configurationReadAndWriteUseDifferentCapabilities() {
        when(securityContextResolver.resolve(principal)).thenReturn(context(7L, 7L));

        service.authorizeConfigRead(principal);
        service.authorizeConfigWrite(principal);

        verify(authorizationService).assertAuthenticatedCapability(
                anyString(), any(), any(), eq(CustomerBehaviorSecurityService.VIEW));
        verify(authorizationService).assertAuthenticatedCapability(
                anyString(), any(), any(), eq(CustomerBehaviorSecurityService.CONFIGURE));
    }

    // ── Principal overloads resolve before authorizing ────────────────────────────────

    @Test
    void thePrincipalOverloadResolvesTheSecurityContextFirst() {
        when(securityContextResolver.resolve(principal)).thenReturn(context(7L, 7L));

        service.authorizeView(principal, filter(List.of(7)));

        verify(securityContextResolver).resolve(principal);
    }
}
