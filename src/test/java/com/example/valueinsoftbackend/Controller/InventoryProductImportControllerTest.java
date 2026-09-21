package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportBatchSummaryResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportMode;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.product.ProductImportErrorReportService;
import com.example.valueinsoftbackend.Service.product.ProductImportTemplateService;
import com.example.valueinsoftbackend.Service.product.ProductImportValidationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Bulk product import: template, validate, preview, confirm, and the error report.
 *
 * <p>This controller does real work, and most of it is authorization shaped by what the request
 * actually does. Two pieces are worth reading before the tests.
 *
 * <p><b>The capability depends on the import mode.</b> {@code ADD_ONLY} needs
 * {@code inventory.item.create}, {@code UPDATE_ONLY} needs {@code inventory.item.edit}, and
 * {@code UPSERT} — which can do either to any row in the file — demands <em>both</em>. A slip that
 * let UPSERT through on one capability would turn a create-only permission into an edit of every
 * existing product the file touches.
 *
 * <p><b>The template download demands cost access on top of item access.</b> The generated CSV
 * carries cost columns, so {@code inventory.pricing.cost.read} is required alongside
 * {@code inventory.item.read} — the same layering the plan praises in
 * {@code CustomerBehaviorSecurityService}.
 *
 * <p>Note that the branch handling here is <em>not</em> the §0g problem: every endpoint passes a
 * real branch to the capability check, so authorization is correct throughout. The gap found is a
 * different one — whether the batch being addressed actually belongs to that branch. See
 * {@link #previewingRowsDoesNotCheckTheBatchBelongsToTheBranch}.
 */
class InventoryProductImportControllerTest {

    private static final String CALLER = "amina";
    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final long BATCH_ID = 4400L;

    private ProductImportTemplateService templateService;
    private ProductImportValidationService validationService;
    private InventoryDraftService draftService;
    private ProductImportErrorReportService errorReportService;
    private AuthorizationService authorizationService;
    private HeavyOperationAdmissionController heavyOperations;
    private InventoryProductImportController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        templateService = Mockito.mock(ProductImportTemplateService.class);
        validationService = Mockito.mock(ProductImportValidationService.class);
        draftService = Mockito.mock(InventoryDraftService.class);
        errorReportService = Mockito.mock(ProductImportErrorReportService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        heavyOperations = Mockito.mock(HeavyOperationAdmissionController.class);

        controller = new InventoryProductImportController(templateService, validationService,
                draftService, errorReportService, authorizationService, heavyOperations);

        when(templateService.buildCsvTemplate(anyInt(), anyInt(), any())).thenReturn("sku,name,cost\n");

        // Run the admitted work inline so the tests can observe what it does.
        when(heavyOperations.execute(anyInt(), any(), any())).thenAnswer(invocation -> {
            Supplier<?> work = invocation.getArgument(2);
            return work.get();
        });
        when(heavyOperations.stream(anyInt(), any(), any())).thenAnswer(invocation -> {
            HeavyOperationAdmissionController.StreamWriter writer = invocation.getArgument(2);
            return (StreamingResponseBody) writer::write;
        });
    }

    // ---------------------------------------------------------------------
    // Template
    // ---------------------------------------------------------------------

    @Test
    void theTemplateRequiresCostAccessOnTopOfItemAccess() {
        // The generated CSV includes cost columns, so item.read alone is not enough — otherwise
        // the template becomes a way to read costs the caller cannot see in the product list.
        controller.downloadTemplate(principal, COMPANY_ID, BRANCH_ID, ProductImportMode.ADD_ONLY);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.read");
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");
    }

    @Test
    void aMissingCostCapabilityStopsTheTemplateBeingBuilt() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");

        assertThrows(ApiException.class, () ->
                controller.downloadTemplate(principal, COMPANY_ID, BRANCH_ID, ProductImportMode.ADD_ONLY));

        verify(templateService, never()).buildCsvTemplate(anyInt(), anyInt(), any());
    }

    @Test
    void theTemplateFilenameNamesTheModeItWasBuiltFor() {
        // The three modes produce different columns, so a file saved from one cannot be reused
        // for another. Putting the mode in the name is what makes that visible on disk.
        ResponseEntity<byte[]> response =
                controller.downloadTemplate(principal, COMPANY_ID, BRANCH_ID, ProductImportMode.UPDATE_ONLY);

        String disposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertNotNull(disposition);
        assertTrue(disposition.contains("products_import_sample_5_update_only.csv"),
                "expected the mode in the filename, got " + disposition);
        assertTrue(disposition.startsWith("attachment"), "a template should download, not display");
    }

    @Test
    void theTemplateIsServedAsUtf8Csv() {
        // The catalogue carries Arabic product names; a template served without an explicit
        // charset renders them as mojibake in Excel.
        ResponseEntity<byte[]> response =
                controller.downloadTemplate(principal, COMPANY_ID, BRANCH_ID, ProductImportMode.ADD_ONLY);

        MediaType contentType = response.getHeaders().getContentType();
        assertNotNull(contentType);
        assertEquals("text/csv", contentType.getType() + "/" + contentType.getSubtype());
        assertEquals(StandardCharsets.UTF_8, contentType.getCharset());
        assertNotNull(response.getBody());
    }

    // ---------------------------------------------------------------------
    // Mode-dependent capability
    // ---------------------------------------------------------------------

    @Test
    void addOnlyImportsRequireCreateAlone() {
        validate(ProductImportMode.ADD_ONLY);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.create");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.item.edit"));
    }

    @Test
    void updateOnlyImportsRequireEditAlone() {
        validate(ProductImportMode.UPDATE_ONLY);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.edit");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.item.create"));
    }

    @Test
    void upsertImportsRequireBothCreateAndEdit() {
        // The important one. An UPSERT file can create some rows and rewrite others, so holding
        // only create must not be enough — otherwise a create-only user edits every existing
        // product the file touches.
        validate(ProductImportMode.UPSERT);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.create");
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.edit");
    }

    @Test
    void anUpsertIsRefusedWhenOnlyCreateIsHeld() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.edit");

        assertThrows(ApiException.class, () -> validate(ProductImportMode.UPSERT));

        Mockito.verifyNoInteractions(validationService);
    }

    @Test
    void validationRunsUnderTheImportAdmissionBudget() {
        // Parsing an uploaded file is memory-heavy, so it is admitted under IMPORT rather than
        // running unbounded alongside every other import in the company.
        validate(ProductImportMode.ADD_ONLY);

        verify(heavyOperations).execute(eq(COMPANY_ID),
                eq(HeavyOperationAdmissionController.Operation.IMPORT), any());
    }

    @Test
    void theUploadedFileAndItsFlagsReachTheValidatorInPosition() {
        // Three adjacent booleans — createMissingCategories, createMissingSuppliers,
        // allowSellingBelowPurchase — and a transposition would silently change what the import
        // is permitted to invent or accept.
        MultipartFile file = Mockito.mock(MultipartFile.class);

        controller.validateImport(principal, COMPANY_ID, BRANCH_ID, ProductImportMode.ADD_ONLY,
                true, false, true, file);

        verify(validationService).validate(CALLER, COMPANY_ID, BRANCH_ID,
                ProductImportMode.ADD_ONLY, true, false, true, file);
    }

    // ---------------------------------------------------------------------
    // Reading a batch
    // ---------------------------------------------------------------------

    @Test
    void theBatchSummaryRefusesABatchBelongingToAnotherBranch() {
        // The good pattern: the service resolves the batch by company and id, and the controller
        // verifies the branch before handing it back. This is exactly the cross-branch check the
        // fix-area endpoints are missing (§0g).
        when(validationService.summary(COMPANY_ID, BATCH_ID)).thenReturn(summary(99));

        ApiException exception = assertThrows(ApiException.class, () ->
                controller.batchSummary(principal, COMPANY_ID, BRANCH_ID, BATCH_ID));

        assertEquals("IMPORT_BATCH_NOT_FOUND", exception.getCode());
    }

    @Test
    void aForeignBatchIsReportedAsNotFoundRatherThanForbidden() {
        // 404 rather than 403 is deliberate: a 403 would confirm the batch exists in some other
        // branch, which is an enumeration oracle over another branch's import history.
        when(validationService.summary(COMPANY_ID, BATCH_ID)).thenReturn(summary(99));

        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class, () ->
                controller.batchSummary(principal, COMPANY_ID, BRANCH_ID, BATCH_ID)).getStatus());
    }

    @Test
    void aBatchInTheCallersOwnBranchIsReturned() {
        ProductImportBatchSummaryResponse summary = summary(BRANCH_ID);
        when(validationService.summary(COMPANY_ID, BATCH_ID)).thenReturn(summary);

        assertSame(summary, controller.batchSummary(principal, COMPANY_ID, BRANCH_ID, BATCH_ID));
    }

    @Test
    void previewingRowsDoesNotCheckTheBatchBelongsToTheBranch() {
        // Recorded, not endorsed — and the one gap in an otherwise careful controller.
        //
        // Four of the five batch-addressed endpoints verify that the batch belongs to the branch,
        // in three different ways: batchSummary compares summary.branchId() itself,
        // downloadErrorReport calls errorReportService.assertBatchAccess(company, branch, batch),
        // and fileDownloadUrl passes the branch into the service. history is branch-scoped in its
        // query.
        //
        // previewRows does none of them. It authorizes inventory.item.read for the caller's own
        // branch — which passes legitimately — and then calls
        // validationService.rows(companyId, batchId, ...) with no branch at all. So a user can
        // page through another branch's imported product rows by supplying that batch id, even
        // though the summary for the same batch is refused.
        //
        // This is not the §0g authorization-scope bug: the capability check here is correct. It is
        // an unchecked object reference, and the rows carry the imported product data — costs and
        // prices included — which is more than the summary it is protected against.
        controller.previewRows(principal, COMPANY_ID, BRANCH_ID, BATCH_ID, "INVALID", 0, 50);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.read");
        verify(validationService).rows(COMPANY_ID, BATCH_ID, "INVALID", 0, 50);
    }

    @Test
    void theHistoryListingIsScopedToTheBranchInTheQueryItself() {
        controller.history(principal, COMPANY_ID, BRANCH_ID, 1, 20);

        verify(validationService).history(COMPANY_ID, BRANCH_ID, 1, 20);
    }

    // ---------------------------------------------------------------------
    // Confirming
    // ---------------------------------------------------------------------

    @Test
    void confirmingRequiresBothDraftCreateAndDraftSubmit() {
        // Confirming turns a validated batch into a submitted draft, so it needs the permission to
        // make one and the permission to submit it. The @EndpointOwnership annotation names only
        // inventory.draft.submit, so the inventory under-reports this endpoint by one capability.
        controller.confirmImport(principal, COMPANY_ID, BRANCH_ID, BATCH_ID, "idem-1", null);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.create");
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.draft.submit");
    }

    @Test
    void authorizationPrecedesTheImportAdmissionLease() {
        // Admission slots are finite per company; acquiring one for a caller who then fails
        // authorization would let unauthorized traffic starve real imports.
        InOrder order = inOrder(authorizationService, heavyOperations);

        controller.confirmImport(principal, COMPANY_ID, BRANCH_ID, BATCH_ID, "idem-1", null);

        // confirmImport checks two capabilities (draft create and draft submit); both come before the lease.
        order.verify(authorizationService, times(2)).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
        order.verify(heavyOperations).execute(anyInt(), any(), any());
    }

    @Test
    void theIdempotencyKeyFromTheHeaderReachesTheDraftService() {
        // The header is required, and it is what stops a retried confirm from creating a second
        // draft out of the same batch.
        controller.confirmImport(principal, COMPANY_ID, BRANCH_ID, BATCH_ID, "idem-42", null);

        verify(draftService).createAndSubmitImport(CALLER, COMPANY_ID, BRANCH_ID, BATCH_ID, null, "idem-42");
    }

    @Test
    void confirmingRunsUnderTheImportAdmissionBudget() {
        controller.confirmImport(principal, COMPANY_ID, BRANCH_ID, BATCH_ID, "idem-1", null);

        verify(heavyOperations).execute(eq(COMPANY_ID),
                eq(HeavyOperationAdmissionController.Operation.IMPORT), any());
    }

    // ---------------------------------------------------------------------
    // Error report
    // ---------------------------------------------------------------------

    @Test
    void theErrorReportChecksBatchAccessBeforeStreamingAnything() {
        // assertBatchAccess is this endpoint's version of the branch check — delegated to the
        // service rather than done inline, but present, unlike previewRows.
        InOrder order = inOrder(errorReportService, heavyOperations);

        controller.downloadErrorReport(principal, COMPANY_ID, BRANCH_ID, BATCH_ID);

        order.verify(errorReportService).assertBatchAccess(COMPANY_ID, BRANCH_ID, BATCH_ID);
        order.verify(heavyOperations).stream(anyInt(), any(), any());
    }

    @Test
    void aRefusedBatchYieldsNoStreamAndNoAdmissionSlot() {
        Mockito.doThrow(new ApiException(HttpStatus.NOT_FOUND, "IMPORT_BATCH_NOT_FOUND", "not found"))
                .when(errorReportService).assertBatchAccess(anyInt(), anyInt(), anyLong());

        assertThrows(ApiException.class, () ->
                controller.downloadErrorReport(principal, COMPANY_ID, BRANCH_ID, BATCH_ID));

        verify(heavyOperations, never()).stream(anyInt(), any(), any());
    }

    @Test
    void theErrorReportIsAdmittedUnderTheCsvBudgetAndDownloadsAsAFile() {
        ResponseEntity<StreamingResponseBody> response =
                controller.downloadErrorReport(principal, COMPANY_ID, BRANCH_ID, BATCH_ID);

        verify(heavyOperations).stream(eq(COMPANY_ID),
                eq(HeavyOperationAdmissionController.Operation.CSV), any());
        String disposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertNotNull(disposition);
        assertTrue(disposition.startsWith("attachment"));
        assertTrue(disposition.contains("products_import_errors.csv"));
    }

    @Test
    void theFileDownloadUrlCarriesTheBranchIntoTheService() {
        controller.fileDownloadUrl(principal, COMPANY_ID, BRANCH_ID, BATCH_ID, "source");

        verify(validationService).fileDownloadUrl(COMPANY_ID, BRANCH_ID, BATCH_ID, "source");
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private void validate(ProductImportMode mode) {
        controller.validateImport(principal, COMPANY_ID, BRANCH_ID, mode,
                false, false, false, Mockito.mock(MultipartFile.class));
    }

    private ProductImportBatchSummaryResponse summary(int branchId) {
        return new ProductImportBatchSummaryResponse(
                BATCH_ID, COMPANY_ID, branchId, "PRODUCTS", "ADD_ONLY", "VALIDATED",
                10, 9, 1, 0, 0, 0, 0, 0, 0,
                "products.csv", CALLER, null,
                null, null, null, null, null, true);
    }
}
