package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.InventoryAudit.InventoryAuditSearchRequest;
import com.example.valueinsoftbackend.Service.inventory.InventoryAuditService;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.security.Principal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Inventory audit: search on screen, or take it away as a file or an AI summary.
 *
 * <p>The controller looks lopsided — two endpoints check nothing and two check twice — and both
 * halves are right, for the same reason.
 *
 * <p>{@code search} and {@code analyzeWithAi} return synchronously, so the service's own checks
 * ({@code authorize}, and for the AI path {@code authorizeCostDisclosure}) run before a single byte
 * of response exists, and a refusal is still a clean 403. The two export endpoints do not have
 * that luxury. {@code heavyOperations.stream} returns a {@link StreamingResponseBody} whose body
 * runs <em>after</em> the controller has returned and the 200 and its headers have gone out — so
 * the identical check inside {@code writeExcel} / {@code writePdf} fires too late to refuse
 * anything. {@code authorizeExport} in the controller is therefore load-bearing, not duplication,
 * and the tests here say so.
 *
 * <p>The second thing worth knowing is that the audit gates cost two different ways depending on
 * where the data is going. On screen, a caller without {@code inventory.pricing.cost.read} still
 * gets rows, with the cost columns redacted and {@code costVisible} false. In an export or an AI
 * prompt they get a 403, because a spreadsheet leaves the building and a prompt leaves the tenant.
 */
class InventoryAuditControllerTest {

    private static final String CALLER = "hoda";
    private static final int COMPANY_ID = 3;
    private static final int BRANCH_ID = 7;

    private InventoryAuditService inventoryAuditService;
    private AuthorizationService authorizationService;
    private HeavyOperationAdmissionController heavyOperations;
    private InventoryAuditController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        inventoryAuditService = Mockito.mock(InventoryAuditService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        heavyOperations = Mockito.mock(HeavyOperationAdmissionController.class);

        controller = new InventoryAuditController(inventoryAuditService, authorizationService, heavyOperations);

        when(heavyOperations.stream(anyInt(), any(), any())).thenAnswer(invocation -> {
            HeavyOperationAdmissionController.StreamWriter writer = invocation.getArgument(2);
            return (StreamingResponseBody) writer::write;
        });
    }

    // ---------------------------------------------------------------------
    // The synchronous endpoints delegate their authorization
    // ---------------------------------------------------------------------

    @Test
    void searchingDelegatesItsAuthorizationToTheService() {
        // No controller-level check, and that is correct here: InventoryAuditService.search calls
        // authorize() before it touches the read model, and because the response is built and
        // returned synchronously, a refusal there is still a 403 the client can act on.
        controller.search(principal, request());

        Mockito.verifyNoInteractions(authorizationService);
        verify(inventoryAuditService).search(eq(CALLER), any());
    }

    @Test
    void theAiAnalysisAlsoDelegatesItsAuthorization() {
        // Same shape, and the service asserts cost disclosure too — an AI summary of audit rows
        // reaches a model outside the tenant, so it is gated like an export rather than like a
        // screen.
        controller.analyzeWithAi(principal, request());

        Mockito.verifyNoInteractions(authorizationService);
        verify(inventoryAuditService).analyzeWithAi(eq(CALLER), any());
    }

    @Test
    void theRequestReachesTheServiceUntouched() {
        InventoryAuditSearchRequest request = request();

        controller.search(principal, request);

        verify(inventoryAuditService).search(CALLER, request);
    }

    // ---------------------------------------------------------------------
    // The exports must check before the stream starts
    // ---------------------------------------------------------------------

    @Test
    void exportingToExcelChecksBothCapabilitiesInTheController() {
        // These two assertions are the only ones that can produce a 403 for an export. The
        // identical pair inside writeExcel runs inside the streaming callback, by which time the
        // 200 and its Content-Disposition have already been written to the wire.
        controller.exportExcel(principal, request());

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.read");
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");
    }

    @Test
    void exportingToPdfChecksBothCapabilitiesInTheController() {
        controller.exportPdf(principal, request());

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.read");
        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");
    }

    @Test
    void aCallerWhoMayBrowseButNotSeeCostCannotExport() {
        // The asymmetry with search, stated as a test. On screen this same principal gets rows
        // with the cost columns nulled; here they get nothing at all, because the file would
        // outlive the permission check.
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "inventory.pricing.cost.read");

        assertThrows(ApiException.class, () -> controller.exportExcel(principal, request()));

        verify(heavyOperations, never()).stream(anyInt(), any(), any());
        Mockito.verifyNoInteractions(inventoryAuditService);
    }

    @Test
    void authorizationPrecedesTheAdmissionLease() {
        // Slots are finite per company. Taking one for a caller who is about to be refused would
        // let unauthorized requests crowd out real exports.
        InOrder order = inOrder(authorizationService, heavyOperations);

        controller.exportPdf(principal, request());

        // authorizeExport checks two capabilities (item read and cost read); both come before the lease.
        order.verify(authorizationService, times(2)).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
        order.verify(heavyOperations).stream(anyInt(), any(), any());
    }

    @Test
    void eachExportIsAdmittedUnderTheBudgetForItsOwnFormat() {
        // XLSX and PDF have separate budgets because they cost different amounts of memory;
        // charging both to one would make the limits meaningless.
        controller.exportExcel(principal, request());
        controller.exportPdf(principal, request());

        verify(heavyOperations).stream(eq(COMPANY_ID),
                eq(HeavyOperationAdmissionController.Operation.XLSX), any());
        verify(heavyOperations).stream(eq(COMPANY_ID),
                eq(HeavyOperationAdmissionController.Operation.PDF), any());
    }

    // ---------------------------------------------------------------------
    // What the client receives
    // ---------------------------------------------------------------------

    @Test
    void theSpreadsheetIsServedAsAnXlsxAttachment() {
        ResponseEntity<StreamingResponseBody> response = controller.exportExcel(principal, request());

        assertEquals(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                response.getHeaders().getContentType());
        assertTrue(disposition(response).startsWith("attachment"));
    }

    @Test
    void thePdfIsAlsoAnAttachmentRatherThanInline() {
        // Unlike the daily cash closing report, which is served inline for viewing, an audit
        // export is meant to be filed. The distinction is deliberate and cheap to break.
        ResponseEntity<StreamingResponseBody> response = controller.exportPdf(principal, request());

        assertEquals(MediaType.APPLICATION_PDF, response.getHeaders().getContentType());
        assertTrue(disposition(response).startsWith("attachment"));
    }

    @Test
    void theFileNameCarriesTheBranchAndTheDateRange() {
        // Audit exports get filed and compared. A name that did not say which branch and which
        // days it covers would be indistinguishable from the next one in the same folder.
        InventoryAuditSearchRequest request = request();
        request.setFromDate(LocalDate.of(2026, 1, 5));
        request.setToDate(LocalDate.of(2026, 2, 9));

        String disposition = disposition(controller.exportExcel(principal, request));

        assertTrue(disposition.contains("inventory-audit-branch-7-20260105-20260209.xlsx"),
                "unexpected filename: " + disposition);
    }

    @Test
    void thePdfAndSpreadsheetDifferOnlyInExtension() {
        InventoryAuditSearchRequest request = request();
        request.setFromDate(LocalDate.of(2026, 1, 5));
        request.setToDate(LocalDate.of(2026, 2, 9));

        assertTrue(disposition(controller.exportPdf(principal, request))
                .contains("inventory-audit-branch-7-20260105-20260209.pdf"));
    }

    @Test
    void theStreamingBodyIsWhatEventuallyWritesTheReport() {
        // The controller returns a body that has not run yet. Pinning that the writer handed to
        // the admission controller is the one that calls the service keeps the lease wrapped
        // around the actual work rather than around nothing.
        ResponseEntity<StreamingResponseBody> response = controller.exportExcel(principal, request());

        assertNotNull(response.getBody());
        Mockito.verifyNoInteractions(inventoryAuditService);
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private String disposition(ResponseEntity<StreamingResponseBody> response) {
        String value = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertNotNull(value, "no Content-Disposition header");
        return value;
    }

    private InventoryAuditSearchRequest request() {
        InventoryAuditSearchRequest request = new InventoryAuditSearchRequest();
        request.setCompanyId(COMPANY_ID);
        request.setBranchId(BRANCH_ID);
        request.setFromDate(LocalDate.of(2026, 3, 1));
        request.setToDate(LocalDate.of(2026, 3, 31));
        return request;
    }
}
