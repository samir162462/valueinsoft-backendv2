package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftKind;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.AcquisitionSource;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptDetailsRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptOperationMode;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptRequest;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Receiving stock — one endpoint, four capability decisions, and two of them branch on the request.
 *
 * <p>The gate is assembled rather than fixed. {@code inventory.draft.create} and
 * {@code inventory.draft.submit} are always required, because a receipt is raised as a draft.
 * {@code inventory.item.create} is added only when the mode is
 * {@code CREATE_PRODUCT_AND_RECEIVE} — receiving into an existing product is not creating one.
 * And then the counterparty capability is an either/or: stock arriving from a customer trade-in
 * asks for {@code clients.tradein.create}, stock arriving from a supplier asks for
 * {@code suppliers.account.edit}. These are the two ends of the business, and the tests below
 * check both that the right one is demanded and that the wrong one is not — a gate that asked for
 * either would let a till clerk with trade-in rights post supplier receipts.
 *
 * <p>Unlike {@code InventoryCatalogController}, this endpoint takes the company and branch
 * straight from the request body with no {@code TenantScopeGuard} in front. That is safe, and the
 * reason is worth writing down: {@code hasAuthenticatedCapability} resolves the tenant context
 * before it looks at any grant, and that resolution throws {@code TENANT_ACCESS_DENIED} /
 * {@code BRANCH_ACCESS_DENIED} for a company or branch the principal does not belong to. A forged
 * tenant in the body is rejected by the capability check itself.
 */
class InventoryProductReceiptControllerTest {

    private static final String CALLER = "yusuf";
    private static final int COMPANY_ID = 6;
    private static final int BRANCH_ID = 2;

    private InventoryDraftService draftService;
    private AuthorizationService authorizationService;
    private InventoryProductReceiptController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        draftService = Mockito.mock(InventoryDraftService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        controller = new InventoryProductReceiptController(draftService, authorizationService);

        when(draftService.createAndSubmitReceipt(anyString(), any()))
                .thenReturn(draft(InventoryDraftStatus.DRAFT));
    }

    // ---------------------------------------------------------------------
    // Mode-dependent capability
    // ---------------------------------------------------------------------

    @Test
    void receivingIntoANewProductAlsoRequiresPermissionToCreateItems() {
        controller.receiveProduct(request(ProductReceiptOperationMode.CREATE_PRODUCT_AND_RECEIVE,
                AcquisitionSource.SUPPLIER), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.create");
    }

    @Test
    void receivingIntoAnExistingProductDoesNotRequireItemCreate() {
        // The distinction is the point of the mode. Adding stock to a product that already exists
        // is not a catalogue change, and demanding item.create for it would force every receiving
        // clerk to hold the permission to invent products.
        controller.receiveProduct(request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT,
                AcquisitionSource.SUPPLIER), principal);

        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.item.create"));
    }

    @Test
    void bothDraftCapabilitiesAreRequiredInEitherMode() {
        // A receipt is never written directly; it is raised as a draft and submitted. So the
        // permission to create the draft and the permission to submit it are both needed, in
        // both modes.
        for (ProductReceiptOperationMode mode : ProductReceiptOperationMode.values()) {
            Mockito.clearInvocations(authorizationService);

            controller.receiveProduct(request(mode, AcquisitionSource.SUPPLIER), principal);

            verify(authorizationService).assertAuthenticatedCapability(
                    CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.create");
            verify(authorizationService).assertAuthenticatedCapability(
                    CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.submit");
        }
    }

    // ---------------------------------------------------------------------
    // The counterparty is an either/or
    // ---------------------------------------------------------------------

    @Test
    void stockTakenInFromACustomerRequiresTradeInRights() {
        controller.receiveProduct(request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT,
                AcquisitionSource.CLIENT_TRADE_IN), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "clients.tradein.create");
    }

    @Test
    void aTradeInDoesNotAlsoDemandSupplierRights() {
        // The branch must be exclusive. A cashier taking a phone in part-exchange has trade-in
        // rights and no business editing supplier accounts; requiring both would make the
        // trade-in path unusable for exactly the role that performs it.
        controller.receiveProduct(request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT,
                AcquisitionSource.CLIENT_TRADE_IN), principal);

        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("suppliers.account.edit"));
    }

    @Test
    void stockArrivingFromASupplierRequiresSupplierRightsAndNotTradeIn() {
        // And the other direction, which is the one that matters for containment: holding
        // clients.tradein.create must not be a way to post supplier receipts, because those
        // create a payable.
        controller.receiveProduct(request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT,
                AcquisitionSource.SUPPLIER), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "suppliers.account.edit");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("clients.tradein.create"));
    }

    @Test
    void anUnspecifiedAcquisitionSourceIsTreatedAsASupplier() {
        // AcquisitionSource.defaultIfNull returns SUPPLIER, so an omitted source takes the
        // supplier path rather than the trade-in one. That is the stricter default for a
        // trade-in-only principal, who is refused rather than quietly admitted.
        ProductReceiptRequest request = request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT, null);

        controller.receiveProduct(request, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "suppliers.account.edit");
    }

    @Test
    void aRequestWithNoReceiptBlockAtAllTakesTheSupplierPath() {
        // getReceipt() can be null, and the null check comes before the enum default. Both
        // null-handling steps have to land on SUPPLIER or an omitted block would skip the
        // counterparty check entirely.
        ProductReceiptRequest request = request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT, null);
        request.setReceipt(null);

        controller.receiveProduct(request, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "suppliers.account.edit");
    }

    // ---------------------------------------------------------------------
    // Nothing is written until every check has passed
    // ---------------------------------------------------------------------

    @Test
    void aDeniedCounterpartyCapabilityStopsTheReceipt() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "suppliers.account.edit");

        assertThrows(ApiException.class, () -> controller.receiveProduct(
                request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT, AcquisitionSource.SUPPLIER),
                principal));

        Mockito.verifyNoInteractions(draftService);
    }

    @Test
    void everyCapabilityIsCheckedBeforeTheDraftIsRaised() {
        InOrder order = inOrder(authorizationService, draftService);

        controller.receiveProduct(request(ProductReceiptOperationMode.CREATE_PRODUCT_AND_RECEIVE,
                AcquisitionSource.SUPPLIER), principal);

        order.verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.create");
        order.verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.create");
        order.verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.submit");
        order.verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "suppliers.account.edit");
        order.verify(draftService).createAndSubmitReceipt(anyString(), any());
    }

    @Test
    void theTenantFromTheBodyIsWhatGetsChecked() {
        // There is no TenantScopeGuard here, so the body's company and branch are what the
        // capability check receives — and that is sufficient, because resolving the tenant context
        // is the first thing hasAuthenticatedCapability does and it refuses a company or branch
        // the principal does not belong to. This test exists so that a later change which starts
        // trusting these values for something other than an authorization check has to notice.
        ProductReceiptRequest request = request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT,
                AcquisitionSource.SUPPLIER);
        request.setCompanyId(41);
        request.setBranchId(88);

        controller.receiveProduct(request, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, 41, 88, "inventory.draft.create");
    }

    @Test
    void theRequestIsHandedToTheServiceUnmodified() {
        ProductReceiptRequest request = request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT,
                AcquisitionSource.SUPPLIER);

        controller.receiveProduct(request, principal);

        verify(draftService).createAndSubmitReceipt(CALLER, request);
    }

    // ---------------------------------------------------------------------
    // The status code reports what actually happened
    // ---------------------------------------------------------------------

    @Test
    void aReceiptHeldForApprovalAnswers202RatherThan201() {
        // 202 is the honest answer when the workflow is in maker-checker mode: the caller's stock
        // is not in inventory yet, it is waiting for a checker. A 201 here would tell the till the
        // receipt had landed.
        when(draftService.createAndSubmitReceipt(anyString(), any()))
                .thenReturn(draft(InventoryDraftStatus.PENDING_APPROVAL));

        ResponseEntity<InventoryDraftModels.DraftResponse> response = controller.receiveProduct(
                request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT, AcquisitionSource.SUPPLIER),
                principal);

        assertEquals(HttpStatus.ACCEPTED, response.getStatusCode());
    }

    @Test
    void aReceiptThatPostedImmediatelyAnswers201() {
        when(draftService.createAndSubmitReceipt(anyString(), any()))
                .thenReturn(draft(InventoryDraftStatus.APPROVED));

        ResponseEntity<InventoryDraftModels.DraftResponse> response = controller.receiveProduct(
                request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT, AcquisitionSource.SUPPLIER),
                principal);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
    }

    @Test
    void onlyPendingApprovalMapsTo202() {
        // Every other terminal or intermediate status reports 201. Pinning the whole enum rather
        // than two cases means a new status cannot silently inherit 201 without this failing.
        for (InventoryDraftStatus status : InventoryDraftStatus.values()) {
            when(draftService.createAndSubmitReceipt(anyString(), any())).thenReturn(draft(status));

            ResponseEntity<InventoryDraftModels.DraftResponse> response = controller.receiveProduct(
                    request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT, AcquisitionSource.SUPPLIER),
                    principal);

            HttpStatus expected = status == InventoryDraftStatus.PENDING_APPROVAL
                    ? HttpStatus.ACCEPTED : HttpStatus.CREATED;
            assertEquals(expected, response.getStatusCode(), "wrong status code for " + status);
        }
    }

    @Test
    void theDraftItselfIsReturnedInTheBody() {
        InventoryDraftModels.DraftResponse created = draft(InventoryDraftStatus.PENDING_APPROVAL);
        when(draftService.createAndSubmitReceipt(anyString(), any())).thenReturn(created);

        ResponseEntity<InventoryDraftModels.DraftResponse> response = controller.receiveProduct(
                request(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT, AcquisitionSource.SUPPLIER),
                principal);

        assertSame(created, response.getBody());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private ProductReceiptRequest request(ProductReceiptOperationMode mode, AcquisitionSource source) {
        ProductReceiptDetailsRequest receipt = new ProductReceiptDetailsRequest();
        receipt.setAcquisitionSource(source);

        ProductReceiptRequest request = new ProductReceiptRequest();
        request.setCompanyId(COMPANY_ID);
        request.setBranchId(BRANCH_ID);
        request.setOperationMode(mode);
        request.setReceipt(receipt);
        request.setIdempotencyKey("idem-receipt-1");
        return request;
    }

    private InventoryDraftModels.DraftResponse draft(InventoryDraftStatus status) {
        return new InventoryDraftModels.DraftResponse(
                1L, "DR-1", InventoryDraftKind.PRODUCT_RECEIPT_EXISTING, status,
                COMPANY_ID, BRANCH_ID, 1, null, "hash", "MAKER_CHECKER",
                11, "yusuf", null, null, null,
                null, null, null,
                null, null, null, null,
                null, null, null,
                null, null, 1L, BigDecimal.ZERO, true, Set.of());
    }
}
