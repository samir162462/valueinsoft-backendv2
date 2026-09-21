package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftKind;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The maker half of the product draft workflow — the complement of
 * {@link InventoryDraftApprovalControllerTest}.
 *
 * <p>Nine endpoints, each gated on one capability, and the value of testing them is almost
 * entirely in which capability each one picked. Three are worth saying out loud:
 *
 * <ul>
 *   <li>{@code withdraw} is gated on {@code inventory.draft.submit}, not on
 *       {@code inventory.draft.cancel}. That reads like a mistake and is not: withdrawing is
 *       un-submitting, so the permission to put a draft in front of a checker is the permission to
 *       take it back. Cancelling is a different act — it ends the draft — and has its own
 *       capability.</li>
 *   <li>{@code clone} is gated on {@code inventory.draft.create}, because a clone <em>is</em> a new
 *       draft, not a read of the old one.</li>
 *   <li>{@code list} passes {@code false, false} where the approval controller passes
 *       {@code true, history}. Both sides are pinned, so a transposition in either surfaces here
 *       rather than as a checker seeing maker drafts.</li>
 * </ul>
 */
class InventoryDraftControllerTest {

    private static final String CALLER = "dalia";
    private static final int COMPANY_ID = 8;
    private static final int BRANCH_ID = 3;
    private static final long DOCUMENT_ID = 512L;

    private InventoryDraftService service;
    private AuthorizationService authorization;
    private InventoryDraftController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        service = Mockito.mock(InventoryDraftService.class);
        authorization = Mockito.mock(AuthorizationService.class);
        controller = new InventoryDraftController(service, authorization);
    }

    // ---------------------------------------------------------------------
    // One capability per endpoint
    // ---------------------------------------------------------------------

    @Test
    void creatingADraftNeedsDraftCreate() {
        InventoryDraftModels.CreateRequest request = createRequest();

        controller.create(request, principal);

        verifyOnlyCapability("inventory.draft.create");
        verify(service).create(CALLER, request);
    }

    @Test
    void readingIsGatedOnDraftReadAcrossAllThreeReadEndpoints() {
        controller.list(COMPANY_ID, BRANCH_ID, null, null, null, 0, 25, principal);
        controller.detail(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, principal);
        controller.activity(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, principal);

        verify(authorization, Mockito.times(3)).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.read");
        verify(authorization, Mockito.times(3)).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
    }

    @Test
    void editingADraftNeedsDraftEditRatherThanCreate() {
        // A maker who may raise drafts is not automatically a maker who may rewrite one that
        // already exists — possibly someone else's.
        controller.update(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, updateRequest(), principal);

        verifyOnlyCapability("inventory.draft.edit");
    }

    @Test
    void submittingNeedsDraftSubmit() {
        controller.submit(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal);

        verifyOnlyCapability("inventory.draft.submit");
    }

    @Test
    void withdrawingNeedsSubmitRatherThanCancel() {
        // The deliberate one. Withdrawing pulls a draft back out of the approval queue, returning
        // it to the maker — it is the inverse of submitting, not a form of cancelling, so it
        // borrows submit's capability. Gating it on cancel instead would let anyone who can end a
        // draft also yank one out from under a checker mid-review.
        controller.withdraw(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal);

        verifyOnlyCapability("inventory.draft.submit");
        verify(authorization, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.draft.cancel"));
    }

    @Test
    void cancellingNeedsItsOwnCapability() {
        controller.cancel(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal);

        verifyOnlyCapability("inventory.draft.cancel");
        verify(authorization, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.draft.submit"));
    }

    @Test
    void cloningNeedsCreateBecauseACloneIsANewDraft() {
        // Gating a clone on draft.read would turn the permission to look at a draft into the
        // permission to make one, which is the whole distinction the maker capabilities draw.
        controller.cloneDraft(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal);

        verifyOnlyCapability("inventory.draft.create");
        verify(authorization, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.draft.read"));
    }

    // ---------------------------------------------------------------------
    // Nothing runs on a denied capability
    // ---------------------------------------------------------------------

    @Test
    void aDeniedCapabilityStopsTheCommandReachingTheService() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorization).assertAuthenticatedCapability(
                        anyString(), anyInt(), anyInt(), anyString());

        assertThrows(ApiException.class, () ->
                controller.submit(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal));

        Mockito.verifyNoInteractions(service);
    }

    @Test
    void theCheckHappensBeforeTheWrite() {
        InOrder order = inOrder(authorization, service);

        controller.update(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, updateRequest(), principal);

        order.verify(authorization).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
        order.verify(service).update(anyString(), anyInt(), anyInt(), anyLong(), any());
    }

    @Test
    void theTenantInTheCreateBodyIsWhatGetsChecked() {
        // create is the one endpoint whose company and branch arrive in the body rather than the
        // query string. It is safe for the same reason as the receipt endpoint — resolving the
        // tenant context is the first thing the capability check does, and it refuses a company or
        // branch the principal does not belong to — and the same values then go to the service, so
        // the check and the write cannot disagree.
        InventoryDraftModels.CreateRequest request = new InventoryDraftModels.CreateRequest(
                41, 88, InventoryDraftKind.CATALOG_PRODUCT, payload(), "idem-create-1");

        controller.create(request, principal);

        verify(authorization).assertAuthenticatedCapability(CALLER, 41, 88, "inventory.draft.create");
        verify(service).create(CALLER, request);
    }

    // ---------------------------------------------------------------------
    // Arguments and status codes
    // ---------------------------------------------------------------------

    @Test
    void theMakerListingIsNotAnApprovalListing() {
        // The two trailing booleans are approvals and approvalHistory. This controller must pass
        // false for both; the approval controller passes true. Passing true here would serve the
        // checker queue to anyone holding draft.read.
        controller.list(COMPANY_ID, BRANCH_ID, InventoryDraftStatus.DRAFT,
                InventoryDraftKind.CATALOG_PRODUCT, "cable", 1, 40, principal);

        verify(service).list(CALLER, COMPANY_ID, BRANCH_ID, InventoryDraftStatus.DRAFT,
                InventoryDraftKind.CATALOG_PRODUCT, "cable", 1, 40, false, false);
    }

    @Test
    void theDocumentIdAndCommandReachEachServiceCallUnchanged() {
        InventoryDraftModels.CommandRequest request = command();

        controller.submit(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, request, principal);
        controller.withdraw(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, request, principal);
        controller.cancel(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, request, principal);
        controller.cloneDraft(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, request, principal);

        verify(service).submit(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID, request);
        verify(service).withdraw(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID, request);
        verify(service).cancel(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID, request);
        verify(service).cloneDraft(CALLER, COMPANY_ID, BRANCH_ID, DOCUMENT_ID, request);
    }

    @Test
    void theTwoEndpointsThatMakeSomethingNewAnswer201() {
        // create and clone both bring a draft into existence; the rest mutate one that already
        // exists and answer 200. A 200 on create would cost the client the Location-style
        // distinction between "made" and "changed".
        assertEquals(HttpStatus.CREATED, controller.create(createRequest(), principal).getStatusCode());
        assertEquals(HttpStatus.CREATED,
                controller.cloneDraft(DOCUMENT_ID, COMPANY_ID, BRANCH_ID, command(), principal).getStatusCode());
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private void verifyOnlyCapability(String capability) {
        verify(authorization).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq(capability));
        verify(authorization).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
    }

    private ObjectNode payload() {
        return JsonNodeFactory.instance.objectNode().put("sku", "SKU-1");
    }

    private InventoryDraftModels.CreateRequest createRequest() {
        return new InventoryDraftModels.CreateRequest(COMPANY_ID, BRANCH_ID,
                InventoryDraftKind.CATALOG_PRODUCT, payload(), "idem-create-1");
    }

    private InventoryDraftModels.UpdateRequest updateRequest() {
        return new InventoryDraftModels.UpdateRequest(2L, payload(), "idem-update-1");
    }

    private InventoryDraftModels.CommandRequest command() {
        return new InventoryDraftModels.CommandRequest(2L, "idem-command-1", null);
    }
}
