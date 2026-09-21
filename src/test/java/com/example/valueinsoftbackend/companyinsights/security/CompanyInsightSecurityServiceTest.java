package com.example.valueinsoftbackend.companyinsights.security;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.ai.service.AiSecurityContext;
import com.example.valueinsoftbackend.ai.service.AiSecurityContextResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

import java.security.Principal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Authorization for Company Smart Insights.
 *
 * The tenant-isolation property here is structural rather than defensive: no method takes a
 * company id at all. It is read from the resolved security context, so a caller has no way to
 * name a company they are not already scoped to. These tests pin that the company reaching
 * `AuthorizationService` is the resolved one, because the alternative — accepting it as a
 * parameter "for convenience" — is a change that would look harmless in review.
 *
 * Every check is company-scoped with a null branch, which is correct for insights: they are
 * computed across the whole company, so branch-scoping them would imply a narrowing that does
 * not exist.
 */
class CompanyInsightSecurityServiceTest {

    private static final long COMPANY_ID = 11L;
    private static final String USERNAME = "company.owner";

    private AiSecurityContextResolver securityContextResolver;
    private AuthorizationService authorizationService;
    private CompanyInsightSecurityService service;

    private final Principal principal = () -> USERNAME;
    private final AiSecurityContext context =
            new AiSecurityContext(COMPANY_ID, 501L, USERNAME, "OWNER", 7L, Set.of(7L));

    @BeforeEach
    void setUp() {
        securityContextResolver = mock(AiSecurityContextResolver.class);
        authorizationService = mock(AuthorizationService.class);
        service = new CompanyInsightSecurityService(securityContextResolver, authorizationService);
        when(securityContextResolver.resolve(principal)).thenReturn(context);
    }

    private String demandedCapability() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(authorizationService).assertAuthenticatedCapability(
                anyString(), any(), any(), captor.capture());
        return captor.getValue();
    }

    // ── One capability per operation ──────────────────────────────────────────────────

    @Test
    void viewingDemandsTheViewCapability() {
        service.authorizeView(principal);
        assertEquals("company.insights.view", demandedCapability());
    }

    @Test
    void configuringDemandsTheConfigureCapability() {
        service.authorizeConfigure(principal);
        assertEquals("company.insights.configure", demandedCapability());
    }

    @Test
    void administeringDemandsTheAdminCapability() {
        service.authorizeAdmin(principal);
        assertEquals("company.insights.admin", demandedCapability());
    }

    @Test
    void theThreeOperationsUseThreeDistinctCapabilities() {
        service.authorizeView(principal);
        service.authorizeConfigure(principal);
        service.authorizeAdmin(principal);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(authorizationService, times(3)).assertAuthenticatedCapability(
                anyString(), any(), any(), captor.capture());

        // Three one-line methods differing only in a constant: collapsing two of them onto
        // one capability would let anyone who can read insights also reconfigure them.
        assertEquals(3, Set.copyOf(captor.getAllValues()).size());
        assertEquals(List.of(
                "company.insights.view",
                "company.insights.configure",
                "company.insights.admin"), captor.getAllValues());
    }

    // ── Tenant isolation ──────────────────────────────────────────────────────────────

    @Test
    void theCompanyComesFromTheResolvedContext() {
        service.authorizeView(principal);

        // No method on this service accepts a company id, so this is the only company that
        // can reach the authorization check.
        verify(authorizationService).assertAuthenticatedCapability(
                eq(USERNAME), eq((int) COMPANY_ID), any(), anyString());
    }

    @Test
    void theUsernameComesFromTheResolvedContextNotThePrincipal() {
        // The resolver may map the principal onto a different stored username; the capability
        // check has to use the resolved one so both sides agree on who is asking.
        AiSecurityContext resolved =
                new AiSecurityContext(COMPANY_ID, 501L, "resolved.user", "OWNER", 7L, Set.of(7L));
        when(securityContextResolver.resolve(principal)).thenReturn(resolved);

        service.authorizeView(principal);

        verify(authorizationService).assertAuthenticatedCapability(
                eq("resolved.user"), any(), any(), anyString());
    }

    @Test
    void everyCheckIsCompanyScopedRatherThanBranchScoped() {
        service.authorizeView(principal);
        service.authorizeConfigure(principal);
        service.authorizeAdmin(principal);

        // Insights are computed across the whole company. A branch here would imply a
        // narrowing the feature does not have.
        verify(authorizationService, times(3)).assertAuthenticatedCapability(
                anyString(), any(), isNull(), anyString());
    }

    // ── Ordering and failure ──────────────────────────────────────────────────────────

    @Test
    void resolvesTheContextBeforeAuthorizing() {
        service.authorizeView(principal);

        // The company and username are inputs to the check, so resolution has to come first;
        // reversing them would authorize against an unresolved identity.
        InOrder order = inOrder(securityContextResolver, authorizationService);
        order.verify(securityContextResolver).resolve(principal);
        order.verify(authorizationService).assertAuthenticatedCapability(
                anyString(), any(), any(), anyString());
    }

    @Test
    void returnsTheResolvedContextToTheCaller() {
        // Callers reuse this context for the query itself, so handing back a different one
        // would let the authorized tenant and the queried tenant diverge.
        assertSame(context, service.authorizeView(principal));
        assertSame(context, service.authorizeConfigure(principal));
        assertSame(context, service.authorizeAdmin(principal));
    }

    @Test
    void aFailedResolutionNeverReachesTheCapabilityCheck() {
        when(securityContextResolver.resolve(principal))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "TENANT_CONTEXT_NOT_FOUND", "No tenant"));

        assertThrows(ApiException.class, () -> service.authorizeView(principal));

        verify(authorizationService, never())
                .assertAuthenticatedCapability(anyString(), any(), any(), anyString());
    }

    @Test
    void aDeniedCapabilityPropagates() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "Denied"))
                .when(authorizationService)
                .assertAuthenticatedCapability(anyString(), any(), any(), eq("company.insights.admin"));

        ApiException error = assertThrows(ApiException.class, () -> service.authorizeAdmin(principal));

        assertEquals("CAPABILITY_DENIED", error.getCode());
    }
}
