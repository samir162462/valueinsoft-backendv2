package com.example.valueinsoftbackend.pricing.dynamic.security;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A façade of ten near-identical one-line methods, each mapping an operation to a capability
 * string. That shape is precisely why it needs a test: every line looks like its neighbours,
 * so a copy-paste that leaves the wrong capability behind reads as correct and changes who
 * can do what.
 *
 * The sharpest case is the adjustment workflow. `submit`, `approve` and `apply` are three
 * separate capabilities forming an approval chain. Collapse any two onto the same string —
 * the easiest possible copy-paste slip here — and whoever can submit a price change can also
 * approve their own. Nothing fails; the workflow just stops being a control.
 */
class DynamicPricingSecurityServiceTest {

    private static final String ACTOR = "pricing.manager";
    private static final int COMPANY_ID = 11;
    private static final int BRANCH_ID = 7;

    private AuthorizationService authorizationService;
    private DynamicPricingSecurityService service;

    @BeforeEach
    void setUp() {
        authorizationService = mock(AuthorizationService.class);
        service = new DynamicPricingSecurityService(authorizationService);
    }

    /** The single capability the call under test demanded. */
    private String demandedCapability() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(authorizationService).assertAuthenticatedCapability(
                eq(ACTOR), eq(COMPANY_ID), any(), captor.capture());
        return captor.getValue();
    }

    // ── One capability per operation ──────────────────────────────────────────────────

    @Test
    void viewingPricingDemandsTheViewCapability() {
        service.requireView(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.view", demandedCapability());
    }

    @Test
    void managingPolicyDemandsThePolicyCapability() {
        service.requirePolicyManage(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.policy.manage", demandedCapability());
    }

    @Test
    void runningRecommendationsDemandsTheRunCapability() {
        service.requireRecommendationRun(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.recommendation.run", demandedCapability());
    }

    @Test
    void previewingAnAdjustmentDemandsThePreviewCapability() {
        service.requireAdjustmentPreview(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.adjustment.preview", demandedCapability());
    }

    @Test
    void creatingAnAdjustmentDemandsTheCreateCapability() {
        service.requireAdjustmentCreate(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.adjustment.create", demandedCapability());
    }

    // ── The approval chain must stay separable ────────────────────────────────────────

    @Test
    void submittingAnAdjustmentDemandsTheSubmitCapability() {
        service.requireAdjustmentSubmit(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.adjustment.submit", demandedCapability());
    }

    @Test
    void approvingAnAdjustmentDemandsTheApproveCapability() {
        service.requireAdjustmentApprove(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.adjustment.approve", demandedCapability());
    }

    @Test
    void applyingAnAdjustmentDemandsTheApplyCapability() {
        service.requireAdjustmentApply(ACTOR, COMPANY_ID, BRANCH_ID);
        assertEquals("inventory.pricing.adjustment.apply", demandedCapability());
    }

    @Test
    void submitApproveAndApplyAreThreeDistinctCapabilities() {
        service.requireAdjustmentSubmit(ACTOR, COMPANY_ID, BRANCH_ID);
        service.requireAdjustmentApprove(ACTOR, COMPANY_ID, BRANCH_ID);
        service.requireAdjustmentApply(ACTOR, COMPANY_ID, BRANCH_ID);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(authorizationService, times(3)).assertAuthenticatedCapability(
                anyString(), anyInt(), any(), captor.capture());

        // Stated as a set comparison rather than three separate assertions, because the
        // failure being guarded against is two of them collapsing onto one string — which
        // individual assertions would still catch, but this states the intent directly.
        assertEquals(3, Set.copyOf(captor.getAllValues()).size());
        assertEquals(List.of(
                "inventory.pricing.adjustment.submit",
                "inventory.pricing.adjustment.approve",
                "inventory.pricing.adjustment.apply"), captor.getAllValues());
    }

    // ── Cost visibility ───────────────────────────────────────────────────────────────

    @Test
    void readingCostIsASoftCheckThatReportsRatherThanThrows() {
        when(authorizationService.hasAuthenticatedCapability(
                ACTOR, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read")).thenReturn(false);

        // Callers use this to decide whether to mask cost columns, so it has to return a
        // verdict rather than abort the whole response.
        assertFalse(service.canReadCost(ACTOR, COMPANY_ID, BRANCH_ID));
    }

    @Test
    void readingCostReportsTrueWhenPermitted() {
        when(authorizationService.hasAuthenticatedCapability(
                ACTOR, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read")).thenReturn(true);

        assertTrue(service.canReadCost(ACTOR, COMPANY_ID, BRANCH_ID));
    }

    @Test
    void editingUsdCostDemandsBothCostVisibilityAndItemEditing() {
        service.requireUsdCostEdit(ACTOR, COMPANY_ID, BRANCH_ID);

        // Two separate assertions, not one. Seeing a cost and changing it are different
        // permissions, and dropping either would silently widen who can reprice stock.
        verify(authorizationService).assertAuthenticatedCapability(
                ACTOR, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");
        verify(authorizationService).assertAuthenticatedCapability(
                ACTOR, COMPANY_ID, BRANCH_ID, "inventory.item.edit");
    }

    @Test
    void editingUsdCostStopsAtTheFirstMissingCapability() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "Denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        ACTOR, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");

        assertThrows(ApiException.class, () -> service.requireUsdCostEdit(ACTOR, COMPANY_ID, BRANCH_ID));

        verify(authorizationService, never()).assertAuthenticatedCapability(
                ACTOR, COMPANY_ID, BRANCH_ID, "inventory.item.edit");
    }

    // ── Scope ─────────────────────────────────────────────────────────────────────────

    @Test
    void policyManagementAcceptsACompanyWideScope() {
        // Alone among these methods, requirePolicyManage takes a nullable branch — pricing
        // policy can be set for the whole company rather than one branch.
        service.requirePolicyManage(ACTOR, COMPANY_ID, null);

        verify(authorizationService).assertAuthenticatedCapability(
                eq(ACTOR), eq(COMPANY_ID), isNull(), eq("inventory.pricing.policy.manage"));
    }

    @Test
    void everyCheckIsScopedToTheBranchItWasGiven() {
        service.requireAdjustmentApply(ACTOR, COMPANY_ID, BRANCH_ID);

        // A capability held on one branch must not authorize an action on another.
        verify(authorizationService).assertAuthenticatedCapability(
                eq(ACTOR), eq(COMPANY_ID), eq(BRANCH_ID), anyString());
    }
}
