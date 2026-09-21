package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftKind;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The checker side of the maker-checker product draft workflow.
 *
 * <p>Every endpoint here is an authorization decision before it is anything else, and the
 * interesting part is that the gate is wider than it first looks. {@code authorizeChecker} demands
 * <em>three</em> capabilities, not one: {@code inventory.draft.read}, the decision capability for
 * the endpoint, and {@code inventory.pricing.cost.read}. The third is deliberate — an approval
 * screen shows the purchase cost of what is about to be posted, so approving implies cost
 * visibility. It is also the one with a consequence nobody appears to have intended; see
 * {@link #listingTheQueueDemandsCostVisibilityOnTopOfTheDecisionCapability}.
 *
 * <p>The other thing worth reading for is the branch argument on {@code updatePolicy}, which is
 * {@code null}. That looks like §0g and is not: the capability it names is declared company-scoped,
 * which is exactly the condition under which a null branch is the correct thing to pass.
 */
class InventoryDraftApprovalControllerTest {

    private static final String CALLER = "nabil";
    private static final int COMPANY_ID = 4;
    private static final int BRANCH_ID = 9;
    private static final long DOCUMENT_ID = 77L;

    private InventoryDraftService service;
    private AuthorizationService authorization;
    private InventoryDraftApprovalController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        service = Mockito.mock(InventoryDraftService.class);
        authorization = Mockito.mock(AuthorizationService.class);
        controller = new InventoryDraftApprovalController(service, authorization);
    }

    // ---------------------------------------------------------------------
    // The three-part checker gate
    // ---------------------------------------------------------------------

    @Test
    void listingTheQueueDemandsCostVisibilityOnTopOfTheDecisionCapability() {
        // Reading the queue is gated on three capabilities, and the third is the surprising one.
        //
        // inventory.pricing.cost.read is seeded (V101) to Owner and Accountant only. V191 seeds the
        // approval queue to BranchManager — draft.read, approve and reject at branch scope — but
        // not cost.read, and Accountant holds cost.read without approve. So under shipped role
        // seeding the only role that can open this queue at all is Owner: a BranchManager is
        // refused on the third assertion of every endpoint in this controller.
        //
        // Recorded rather than changed, because which half is wrong is a product decision. Either
        // the approval screen should not show cost — in which case this assertion goes — or
        // BranchManager should be granted cost.read, which widens what that role sees everywhere
        // else cost.read is checked.
        controller.list(COMPANY_ID, BRANCH_ID, null, false, null, null, 0, 25, principal);

        verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.read");
        verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.approve");
        verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");
    }

    @Test
    void aCallerWithoutCostVisibilityNeverReachesTheService() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorization).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");

        assertThrows(ApiException.class, () ->
                controller.list(COMPANY_ID, BRANCH_ID, null, false, null, null, 0, 25, principal));

        Mockito.verifyNoInteractions(service);
    }

    @Test
    void theCountsEndpointUsesTheSameCheckerGate() {
        // The counts feed a dashboard badge. It is a small payload, but it discloses how much
        // value is sitting unapproved in a branch, so it is gated identically.
        controller.counts(COMPANY_ID, BRANCH_ID, principal);

        verifyCheckerGate("inventory.draft.approve");
        verify(service).approvalCounts(CALLER, COMPANY_ID, BRANCH_ID);
    }

    @Test
    void openingOneDraftUsesTheSameCheckerGate() {
        controller.detail(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, principal);

        verifyCheckerGate("inventory.draft.approve");
        verify(service).detail(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID);
    }

    @Test
    void theActivityTrailUsesTheSameCheckerGate() {
        controller.activity(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, principal);

        verifyCheckerGate("inventory.draft.approve");
        verify(service).activity(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID);
    }

    @Test
    void everyCapabilityIsCheckedBeforeTheDraftIsTouched() {
        InOrder order = inOrder(authorization, service);

        controller.detail(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, principal);

        order.verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.read");
        order.verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.approve");
        order.verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");
        order.verify(service).detail(anyString(), anyInt(), anyInt(), Mockito.anyLong());
    }

    @Test
    void theDraftIdAndBranchAreCarriedIntoTheServiceUnchanged() {
        // The controller does no cross-branch check of its own — it hands the branch to the
        // service, which resolves the draft by company, branch and id together. That is the
        // correct shape: a draft from another branch simply does not resolve.
        controller.detail(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, principal);

        verify(service).detail(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID);
    }

    // ---------------------------------------------------------------------
    // Approve and reject are separate capabilities — at this layer
    // ---------------------------------------------------------------------

    @Test
    void approvingIsGatedOnTheApproveCapability() {
        controller.approve(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal);

        verifyCheckerGate("inventory.draft.approve");
        verify(authorization, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.draft.reject"));
    }

    @Test
    void rejectingIsGatedOnTheRejectCapabilityAndNotOnApprove() {
        // At this layer the split is real: rejecting a draft asks for inventory.draft.reject, and
        // inventory.draft.approve is never consulted.
        //
        // It does not survive the next layer. InventoryDraftService.reject calls
        // requireApprovalCapabilities, which asserts inventory.draft.approve — so a principal
        // holding reject without approve passes the controller and is refused by the service.
        // The two capabilities are declared separately (V191) and seeded together to
        // BranchManager, so nothing shipped exercises the difference; but a tenant who grants
        // reject alone, intending a reviewer who can send work back without being able to post it,
        // gets a role that cannot do anything. Either the service should assert the capability its
        // caller named, or inventory.draft.reject should be retired as a distinction that isn't.
        controller.reject(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, rejection(), principal);

        verifyCheckerGate("inventory.draft.reject");
        verify(authorization, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.draft.approve"));
    }

    @Test
    void aFailedDecisionCapabilityStopsThePostingEntirely() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorization).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.approve");

        assertThrows(ApiException.class, () ->
                controller.approve(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal));

        Mockito.verifyNoInteractions(service);
    }

    @Test
    void theDecisionRequestReachesTheServiceIntact() {
        // expectedVersion and idempotencyKey are what make a double-click harmless; dropping
        // either turns a retry into a second posting.
        InventoryDraftModels.CommandRequest request = command();

        controller.approve(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, request, principal);

        verify(service).approve(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID, request);
    }

    @Test
    void theRejectionReasonReachesTheServiceIntact() {
        InventoryDraftModels.RejectRequest request = rejection();

        controller.reject(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, request, principal);

        verify(service).reject(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID, request);
    }

    // ---------------------------------------------------------------------
    // Listing arguments
    // ---------------------------------------------------------------------

    @Test
    void theQueueIsRequestedInApprovalsModeRatherThanAsAPlainDraftList() {
        // The second-to-last argument is the approvals flag. This controller shares its service
        // with InventoryDraftController, and passing false here would quietly return the maker's
        // own drafts through the checker's endpoint.
        controller.list(COMPANY_ID, BRANCH_ID, null, false, null, null, 0, 25, principal);

        verify(service).list(CALLER, COMPANY_ID, BRANCH_ID, null, null, null, 0, 25, true, false);
    }

    @Test
    void theHistoryFlagTravelsToTheEndOfTheArgumentListWithoutBeingSwappedForApprovals() {
        // history is the fourth parameter on the endpoint and the tenth argument to the service,
        // immediately after the approvals flag it is easily transposed with. A swap would serve
        // the maker's live drafts whenever the checker asked for decided history.
        controller.list(COMPANY_ID, BRANCH_ID, InventoryDraftStatus.APPROVED, true,
                InventoryDraftKind.CATALOG_PRODUCT, "screen", 2, 50, principal);

        verify(service).list(CALLER, COMPANY_ID, BRANCH_ID, InventoryDraftStatus.APPROVED,
                InventoryDraftKind.CATALOG_PRODUCT, "screen", 2, 50, true, true);
    }

    // ---------------------------------------------------------------------
    // Policy
    // ---------------------------------------------------------------------

    @Test
    void readingThePolicyOnlyNeedsOrdinaryDraftRead() {
        // Reading which workflow mode a branch is in is not a checker action, so it is not behind
        // the three-part gate — and notably not behind cost.read.
        controller.policy(COMPANY_ID, BRANCH_ID, principal);

        verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.read");
        verify(authorization, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.pricing.cost.read"));
    }

    @Test
    void changingThePolicyIsCheckedWithANullBranchBecauseTheCapabilityIsCompanyScoped() {
        // This is the null-branch pattern from §0g, and here it is the correct one.
        //
        // The rule established there is that a null branch is safe if and only if the capability's
        // platform_capabilities.scope_type is 'company'. inventory.draft.policy.manage is declared
        // exactly that (V191), and V191 grants it only to Owner at company scope — so the null
        // cannot silently resolve to the caller's own branch and let a branch-scoped grant
        // through, which is the whole mechanism of §0g.
        //
        // The service then re-asserts the same capability with the real branch
        // (InventoryDraftService.updatePolicy), so the check happens twice with the wider form
        // first. This is the resolve-then-authorize idiom the fix-area endpoints should copy, and
        // the test exists so that a later change to the declared scope_type is not silently safe.
        controller.updatePolicy(COMPANY_ID, BRANCH_ID, policyUpdate(), principal);

        verify(authorization).assertAuthenticatedCapability(
                eq(CALLER), eq(COMPANY_ID), isNull(), eq("inventory.draft.policy.manage"));
    }

    @Test
    void theRealBranchStillReachesTheServiceEvenThoughTheCheckWasCompanyWide() {
        // The null is for the capability check only. The write itself is per-branch, so losing the
        // branch here would rewrite the wrong branch's policy — or, worse, a nullable path would
        // make "which branch" ambiguous at the point of the UPDATE.
        InventoryDraftModels.PolicyUpdateRequest request = policyUpdate();

        controller.updatePolicy(COMPANY_ID, BRANCH_ID, request, principal);

        verify(service).updatePolicy(CALLER, COMPANY_ID, BRANCH_ID, request);
    }

    @Test
    void aDeniedPolicyChangeWritesNothing() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorization).assertAuthenticatedCapability(
                        anyString(), anyInt(), isNull(), anyString());

        assertThrows(ApiException.class, () ->
                controller.updatePolicy(COMPANY_ID, BRANCH_ID, policyUpdate(), principal));

        verify(service, never()).updatePolicy(anyString(), anyInt(), anyInt(), any());
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private void verifyCheckerGate(String decisionCapability) {
        verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.read");
        verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, decisionCapability);
        verify(authorization).assertAuthenticatedCapability(CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");
    }

    private InventoryDraftModels.CommandRequest command() {
        return new InventoryDraftModels.CommandRequest(3L, "idem-approve-1", "looks right");
    }

    private InventoryDraftModels.RejectRequest rejection() {
        return new InventoryDraftModels.RejectRequest(3L, "idem-reject-1", "cost is wrong");
    }

    private InventoryDraftModels.PolicyUpdateRequest policyUpdate() {
        return new InventoryDraftModels.PolicyUpdateRequest("MAKER_CHECKER", 5L, "tightening control");
    }
}
