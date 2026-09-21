package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogLifecycleRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogProductSaveRequest;
import com.example.valueinsoftbackend.Service.inventory.InventoryCatalogService;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Product master data — and, for the purposes of this plan, the controller other controllers
 * should be read against.
 *
 * <p>Two things it does that §0g's casualties do not.
 *
 * <p><b>It resolves the tenant scope before authorizing, and authorizes against the resolved
 * scope.</b> {@code authorize} calls {@code TenantScopeGuard.requireScope} with the client's
 * company and branch, gets back what that principal is actually entitled to, and passes
 * <em>that</em> to the capability check. So a branch id in the query string is a request, not an
 * assertion. This is the first of the three correct idioms the plan names.
 *
 * <p><b>It then overwrites the request body with the resolved scope.</b> Every write endpoint calls
 * {@code request.setCompanyId(scope.companyId())} and {@code setBranchId(scope.branchId())} before
 * handing the body on, so a forged tenant in the JSON cannot survive into the service. Tests below
 * pin this, because it is a line that looks redundant and is not.
 *
 * <p>Where it is less consistent is cost. Reads redact, the edit path refuses the write, and the
 * create path does neither — see {@link #creatingAProductNeverConsultsCostVisibility}.
 */
class InventoryCatalogControllerTest {

    private static final String CALLER = "rania";
    private static final int RESOLVED_COMPANY = 12;
    private static final int RESOLVED_BRANCH = 5;
    private static final long PRODUCT_ID = 900L;

    private InventoryCatalogService service;
    private InventoryDraftService draftService;
    private AuthorizationService authorizationService;
    private TenantScopeGuard tenantScopeGuard;
    private InventoryCatalogController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        service = Mockito.mock(InventoryCatalogService.class);
        draftService = Mockito.mock(InventoryDraftService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        tenantScopeGuard = Mockito.mock(TenantScopeGuard.class);

        controller = new InventoryCatalogController(service, draftService, authorizationService, tenantScopeGuard);

        when(tenantScopeGuard.requireScope(anyString(), any(), any()))
                .thenReturn(new TenantScopeGuard.ResolvedTenantScope(RESOLVED_COMPANY, RESOLVED_BRANCH));
    }

    // ---------------------------------------------------------------------
    // Resolve, then authorize
    // ---------------------------------------------------------------------

    @Test
    void theCapabilityIsCheckedAgainstTheResolvedScopeAndNotTheRequestedOne() {
        // The heart of the idiom. The caller asks for company 99 / branch 42; the guard resolves
        // them to 12 / 5; the capability check uses 12 / 5. A controller that checked the
        // requested pair instead would be asking "may you do this in the branch you claim",
        // which is the §0g mistake in a different dress.
        controller.metadata(principal, 99, 42);

        verify(tenantScopeGuard).requireScope(CALLER, 99, 42);
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.item.read");
    }

    @Test
    void theResolvedScopeIsWhatReachesTheService() {
        controller.metadata(principal, 99, 42);

        verify(service).metadata(RESOLVED_COMPANY, RESOLVED_BRANCH);
    }

    @Test
    void aRefusedScopeStopsEverythingBeforeTheCapabilityCheck() {
        // requireScope throwing means the principal has no standing in that tenant at all, which
        // is a different answer from "you lack this capability" and must come first.
        when(tenantScopeGuard.requireScope(anyString(), any(), any()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "TENANT_SCOPE_DENIED", "denied"));

        assertThrows(ApiException.class, () -> controller.metadata(principal, 99, 42));

        Mockito.verifyNoInteractions(authorizationService, service);
    }

    @Test
    void aResolvedNullBranchIsPassedThroughToTheCapabilityCheck() {
        // A null branch here is not the §0g pattern. There the null was written literally into the
        // call by the endpoint; here it is what the guard resolved, meaning this principal is a
        // company-level user with no branch of their own. The capability check receives the truth
        // about the caller rather than a widening the caller supplied.
        //
        // The check refuses in this test on purpose. Past it, metadata hands the branch to
        // InventoryCatalogService.metadata(int, int), which cannot take a null, so letting the call
        // through would fail on the unboxing rather than on anything this test is about. Over HTTP
        // branchId is a required parameter, so that endpoint never resolves a null branch.
        when(tenantScopeGuard.requireScope(anyString(), any(), any()))
                .thenReturn(new TenantScopeGuard.ResolvedTenantScope(RESOLVED_COMPANY, null));
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(anyString(), any(), any(), anyString());

        assertThrows(ApiException.class, () -> controller.metadata(principal, RESOLVED_COMPANY, null));

        verify(authorizationService).assertAuthenticatedCapability(
                eq(CALLER), eq(RESOLVED_COMPANY), isNull(), eq("inventory.item.read"));
        Mockito.verifyNoInteractions(service);
    }

    @Test
    void authorizationPrecedesEveryServiceCall() {
        InOrder order = inOrder(tenantScopeGuard, authorizationService, service);

        controller.getProduct(principal, PRODUCT_ID, RESOLVED_COMPANY, RESOLVED_BRANCH);

        order.verify(tenantScopeGuard).requireScope(anyString(), any(), any());
        order.verify(authorizationService).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.item.read"));
        order.verify(service).get(anyInt(), anyInt(), anyLong());
    }

    // ---------------------------------------------------------------------
    // Cost redaction on reads
    // ---------------------------------------------------------------------

    @Test
    void aProductReadWithoutCostVisibilityHasItsBuyPriceBlanked() {
        Map<String, Object> product = productWithCost();
        when(service.get(RESOLVED_COMPANY, RESOLVED_BRANCH, PRODUCT_ID)).thenReturn(product);
        denyCostVisibility();

        Map<String, Object> response = controller.getProduct(principal, PRODUCT_ID, RESOLVED_COMPANY, RESOLVED_BRANCH);

        assertNull(response.get("buyPrice"));
    }

    @Test
    void everyUnitRowLosesItsPurchasePriceToo() {
        // The aggregate carries cost twice — once at the top and once per unit of measure. Blanking
        // only the top-level field would leave the same number visible one level down, which is
        // the failure mode this test exists for.
        Map<String, Object> product = productWithCost();
        when(service.get(RESOLVED_COMPANY, RESOLVED_BRANCH, PRODUCT_ID)).thenReturn(product);
        denyCostVisibility();

        Map<String, Object> response = controller.getProduct(principal, PRODUCT_ID, RESOLVED_COMPANY, RESOLVED_BRANCH);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> units = (List<Map<String, Object>>) response.get("units");
        units.forEach(unit -> assertNull(unit.get("purchasePrice"), "unit cost survived redaction"));
    }

    @Test
    void redactionBlanksTheFieldRatherThanRemovingIt() {
        // Nulling rather than deleting keeps the response shape identical for both kinds of
        // caller, so a client cannot infer the viewer's permissions from the presence of a key —
        // and cannot break on a missing one.
        Map<String, Object> product = productWithCost();
        when(service.get(RESOLVED_COMPANY, RESOLVED_BRANCH, PRODUCT_ID)).thenReturn(product);
        denyCostVisibility();

        Map<String, Object> response = controller.getProduct(principal, PRODUCT_ID, RESOLVED_COMPANY, RESOLVED_BRANCH);

        assertTrue(response.containsKey("buyPrice"));
    }

    @Test
    void costSurvivesForACallerWhoIsAllowedToSeeIt() {
        Map<String, Object> product = productWithCost();
        when(service.get(RESOLVED_COMPANY, RESOLVED_BRANCH, PRODUCT_ID)).thenReturn(product);
        allowCostVisibility();

        Map<String, Object> response = controller.getProduct(principal, PRODUCT_ID, RESOLVED_COMPANY, RESOLVED_BRANCH);

        assertEquals(1200, response.get("buyPrice"));
    }

    @Test
    void aMissingProductDoesNotTripTheRedactionPass() {
        // redactCostIfRequired is null-tolerant. It matters because the service can legitimately
        // hand back nothing, and a NullPointerException here would turn a clean 404 into a 500.
        when(service.get(anyInt(), anyInt(), anyLong())).thenReturn(null);
        denyCostVisibility();

        assertDoesNotThrow(() -> controller.getProduct(principal, PRODUCT_ID, RESOLVED_COMPANY, RESOLVED_BRANCH));
    }

    @Test
    void theMetadataEndpointIsNotRedacted() {
        // Deliberately recorded as correct rather than as a gap. metadata returns brands, tags,
        // units of measure, templates, classifications and a productOptions list of
        // id/name/sku/itemType — no cost column anywhere in the query — so there is nothing to
        // redact. If a cost field is ever added to that payload, this test is the reminder that
        // the redaction pass does not cover it.
        controller.metadata(principal, RESOLVED_COMPANY, RESOLVED_BRANCH);

        verify(authorizationService, never()).hasAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
    }

    // ---------------------------------------------------------------------
    // Create
    // ---------------------------------------------------------------------

    @Test
    void creatingAProductNeedsItemCreateAndBothDraftCapabilities() {
        // Creating a catalog product does not write the product — it raises a draft for a checker.
        // So the caller needs permission to create the item, and permission to create and submit
        // the draft that carries it.
        controller.createProduct(principal, "idem-1", saveRequest());

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.item.create");
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.draft.create");
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.draft.submit");
    }

    @Test
    void aForgedTenantInTheRequestBodyIsOverwrittenBeforeItReachesTheService() {
        // The body arrives claiming company 99 / branch 42. The guard resolved 12 / 5. The
        // controller stamps the resolved pair over the body, so the draft is raised where the
        // caller actually is. Without these two lines the capability check would be correct and
        // the write would still land in the wrong tenant.
        InventoryCatalogProductSaveRequest request = saveRequest();
        request.setCompanyId(99);
        request.setBranchId(42);

        controller.createProduct(principal, "idem-1", request);

        assertEquals(RESOLVED_COMPANY, request.getCompanyId().intValue());
        assertEquals(RESOLVED_BRANCH, request.getBranchId().intValue());
        verify(draftService).createAndSubmitCatalog(CALLER, request, "idem-1");
    }

    @Test
    void creatingAProductNeverConsultsCostVisibility() {
        // Recorded, not endorsed.
        //
        // The edit path treats inventory.pricing.cost.read as a write gate as well as a read gate:
        // updateProduct passes canViewCost into the service as allowCostChange, and
        // InventoryCatalogService.update zeroes buyPrice and nulls every unit purchasePrice when
        // it is false. The create path does none of that. It serialises the request — buyPrice and
        // unit costs included — straight into the draft payload, and when the checker approves,
        // InventoryDraftService.postCatalog calls catalogService.create(request, actor, true) with
        // allowCostChange hardcoded.
        //
        // So a maker who cannot see cost can still set it, and the number posts verbatim. An
        // InventoryClerk is exactly that principal: V191 grants draft.read/create/edit/submit/cancel
        // and V101 withholds cost.read.
        //
        // What makes this a gap in consistency rather than a hole is the checker. Every approver
        // is required to hold cost.read, so a human who can see the number reviews it before it
        // posts — and the hardcoded true on the posting call is defensible on exactly that ground,
        // since the actor at that moment is the checker. The edit path simply declined to rely on
        // the review and this one does. Worth settling in one direction: either cost is a
        // capability-gated field everywhere it is written, or the maker-checker review is what
        // governs it and updateProduct is being needlessly strict.
        controller.createProduct(principal, "idem-1", saveRequest());

        verify(authorizationService, never()).hasAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.pricing.cost.read"));
    }

    @Test
    void theIdempotencyKeyReachesTheDraftService() {
        InventoryCatalogProductSaveRequest request = saveRequest();

        controller.createProduct(principal, "idem-catalog-9", request);

        verify(draftService).createAndSubmitCatalog(CALLER, request, "idem-catalog-9");
    }

    // ---------------------------------------------------------------------
    // Update and lifecycle
    // ---------------------------------------------------------------------

    @Test
    void updatingAProductNeedsEditRatherThanCreate() {
        controller.updateProduct(principal, PRODUCT_ID, saveRequest());

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.item.edit");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.item.create"));
    }

    @Test
    void anEditorWhoCannotSeeCostCannotChangeItEither() {
        // The flag passed here is what stops a cost write, one layer down. It is the same boolean
        // that drives redaction of the response, used for two different purposes.
        denyCostVisibility();
        InventoryCatalogProductSaveRequest request = saveRequest();

        controller.updateProduct(principal, PRODUCT_ID, request);

        verify(service).update(PRODUCT_ID, request, CALLER, false);
    }

    @Test
    void anEditorWhoCanSeeCostIsAllowedToChangeIt() {
        allowCostVisibility();
        InventoryCatalogProductSaveRequest request = saveRequest();

        controller.updateProduct(principal, PRODUCT_ID, request);

        verify(service).update(PRODUCT_ID, request, CALLER, true);
    }

    @Test
    void theUpdateResponseIsRedactedAsWellAsTheWrite() {
        // Both halves matter: the write is refused and the echo is blanked. Returning the stored
        // cost in the response to a caller who was just prevented from setting it would hand over
        // the number anyway.
        when(service.update(anyLong(), any(), anyString(), Mockito.anyBoolean()))
                .thenReturn(productWithCost());
        denyCostVisibility();

        Map<String, Object> response = controller.updateProduct(principal, PRODUCT_ID, saveRequest());

        assertNull(response.get("buyPrice"));
    }

    @Test
    void aForgedTenantIsOverwrittenOnTheUpdatePathToo() {
        InventoryCatalogProductSaveRequest request = saveRequest();
        request.setCompanyId(99);
        request.setBranchId(42);

        controller.updateProduct(principal, PRODUCT_ID, request);

        assertEquals(RESOLVED_COMPANY, request.getCompanyId().intValue());
        assertEquals(RESOLVED_BRANCH, request.getBranchId().intValue());
    }

    @Test
    void changingLifecycleNeedsEditAndCarriesTheResolvedTenant() {
        // Archiving a stock-bearing product is an edit, not a delete, and is gated as one.
        InventoryCatalogLifecycleRequest request = lifecycleRequest();
        request.setCompanyId(99);
        request.setBranchId(42);

        controller.changeLifecycle(principal, PRODUCT_ID, request);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.item.edit");
        assertEquals(RESOLVED_COMPANY, request.getCompanyId().intValue());
        assertEquals(RESOLVED_BRANCH, request.getBranchId().intValue());
        verify(service).changeLifecycle(PRODUCT_ID, request, CALLER);
    }

    @Test
    void theLifecycleResponseIsRedactedDespiteNoCostFlagBeingPassedIn() {
        // changeLifecycle is the one write that does not pass a cost flag to the service — a
        // lifecycle change cannot alter a price — but it still redacts what comes back, because
        // the service returns the whole aggregate.
        when(service.changeLifecycle(anyLong(), any(), anyString())).thenReturn(productWithCost());
        denyCostVisibility();

        Map<String, Object> response = controller.changeLifecycle(principal, PRODUCT_ID, lifecycleRequest());

        assertNull(response.get("buyPrice"));
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private void denyCostVisibility() {
        when(authorizationService.hasAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.pricing.cost.read")).thenReturn(false);
    }

    private void allowCostVisibility() {
        when(authorizationService.hasAuthenticatedCapability(
                CALLER, RESOLVED_COMPANY, RESOLVED_BRANCH, "inventory.pricing.cost.read")).thenReturn(true);
    }

    private Map<String, Object> productWithCost() {
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("uomCode", "PCS");
        unit.put("purchasePrice", 1150);

        Map<String, Object> second = new LinkedHashMap<>();
        second.put("uomCode", "BOX");
        second.put("purchasePrice", 13800);

        List<Map<String, Object>> units = new ArrayList<>();
        units.add(unit);
        units.add(second);

        Map<String, Object> product = new LinkedHashMap<>();
        product.put("productId", PRODUCT_ID);
        product.put("buyPrice", 1200);
        product.put("retailPrice", 1800);
        product.put("units", units);
        return product;
    }

    private InventoryCatalogProductSaveRequest saveRequest() {
        InventoryCatalogProductSaveRequest request = new InventoryCatalogProductSaveRequest();
        request.setCompanyId(RESOLVED_COMPANY);
        request.setBranchId(RESOLVED_BRANCH);
        return request;
    }

    private InventoryCatalogLifecycleRequest lifecycleRequest() {
        InventoryCatalogLifecycleRequest request = new InventoryCatalogLifecycleRequest();
        request.setCompanyId(RESOLVED_COMPANY);
        request.setBranchId(RESOLVED_BRANCH);
        return request;
    }
}
