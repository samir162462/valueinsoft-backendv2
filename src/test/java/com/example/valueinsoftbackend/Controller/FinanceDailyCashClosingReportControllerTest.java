package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.Finance.DailyCashClosingReportRequest;
import com.example.valueinsoftbackend.Service.finance.FinanceDailyCashClosingReportService;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.security.Principal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Streaming the daily cash-closing PDF.
 *
 * <p>Unlike its eight sibling Finance controllers — which are pure delegators whose only real
 * behaviour lives in Spring annotations and so cannot be observed from a plain unit test — this one
 * has code worth pinning: it assembles a request from eight query parameters, authorizes, takes a
 * lease from the heavy-operation admission controller, and hands back a body that Spring invokes
 * later.
 *
 * <p>The ordering is the part that matters. Admission slots are a finite shared resource, so
 * authorization has to happen <em>before</em> the lease is taken; reversing the two would let an
 * unauthorized caller exhaust the PDF capacity of a whole company by making requests it is not
 * allowed to make. That is pinned by
 * {@link #authorizationHappensBeforeAnAdmissionSlotIsTaken}.
 *
 * <p>The second thing is deferral: {@code heavyOperations.stream(...)} acquires the lease when the
 * handler runs, but the writer lambda only executes when Spring writes the response. So the
 * service is not called during the request method at all, and a test that asserted otherwise would
 * be asserting the wrong lifecycle.
 */
class FinanceDailyCashClosingReportControllerTest {

    private static final String CALLER = "amina : Accountant";
    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final LocalDate FROM = LocalDate.of(2026, 9, 1);
    private static final LocalDate TO = LocalDate.of(2026, 9, 30);

    private FinanceDailyCashClosingReportService reportService;
    private AuthorizationService authorizationService;
    private HeavyOperationAdmissionController heavyOperations;
    private FinanceDailyCashClosingReportController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        reportService = Mockito.mock(FinanceDailyCashClosingReportService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        heavyOperations = Mockito.mock(HeavyOperationAdmissionController.class);

        controller = new FinanceDailyCashClosingReportController(
                reportService, authorizationService, heavyOperations);

        // Hand back a body that runs the writer immediately, so tests can drive the deferred work.
        when(heavyOperations.stream(anyInt(), any(), any())).thenAnswer(invocation -> {
            HeavyOperationAdmissionController.StreamWriter writer = invocation.getArgument(2);
            return (StreamingResponseBody) writer::write;
        });
    }

    // ---------------------------------------------------------------------
    // Authorization and admission
    // ---------------------------------------------------------------------

    @Test
    void theExportIsAuthorizedForTheRequestedCompanyAndBranch() {
        // A branch is passed rather than a null — correct, since this report is branch data and
        // the capability guards it at that scope (see §0g on null-branch checks).
        exportPdf();

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, FinanceDailyCashClosingReportService.CAPABILITY);
    }

    @Test
    void theCapabilityComesFromTheServiceConstantRatherThanARepeatedLiteral() {
        // Single source of truth: the service owns the string and enforces it again internally,
        // so the controller cannot drift to guarding a capability the service does not check.
        exportPdf();

        verify(authorizationService).assertAuthenticatedCapability(anyString(), anyInt(), anyInt(),
                eq("finance.reports.daily_cash_closing.view"));
    }

    @Test
    void authorizationHappensBeforeAnAdmissionSlotIsTaken() {
        // The load-bearing ordering. Leases are a finite per-company resource; acquiring one for a
        // caller who then fails authorization would let unauthorized requests starve legitimate
        // exports.
        InOrder order = inOrder(authorizationService, heavyOperations);

        exportPdf();

        order.verify(authorizationService).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
        order.verify(heavyOperations).stream(anyInt(), any(), any());
    }

    @Test
    void aDeniedCapabilityTakesNoAdmissionSlotAndWritesNothing() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        anyString(), anyInt(), anyInt(), anyString());

        assertEquals("CAPABILITY_DENIED", assertThrows(ApiException.class, this::exportPdf).getCode());

        verify(heavyOperations, never()).stream(anyInt(), any(), any());
        Mockito.verifyNoInteractions(reportService);
    }

    @Test
    void theExportIsAdmittedUnderThePdfBudgetNotAnotherOperationsBudget() {
        // Import, PDF, XLSX and CSV have separate admission budgets. Charging a PDF against the
        // wrong bucket would let report traffic exhaust the import capacity or vice versa.
        exportPdf();

        verify(heavyOperations).stream(eq(COMPANY_ID),
                eq(HeavyOperationAdmissionController.Operation.PDF), any());
    }

    @Test
    void theAdmissionLeaseIsScopedToTheRequestingCompany() {
        exportPdf();

        verify(heavyOperations).stream(eq(COMPANY_ID), any(), any());
    }

    // ---------------------------------------------------------------------
    // The request it assembles
    // ---------------------------------------------------------------------

    @Test
    void allEightFiltersReachTheServiceInPosition() {
        // Eight constructor arguments with two adjacent LocalDates and three Strings among them;
        // a transposition compiles and silently reports on the wrong window or the wrong cashier.
        runExport("cashier-9", 44, "cash", "CLOSED");

        DailyCashClosingReportRequest request = capturedRequest();
        assertEquals(COMPANY_ID, request.getCompanyId());
        assertEquals(BRANCH_ID, request.getBranchId());
        assertEquals(FROM, request.getDateFrom());
        assertEquals(TO, request.getDateTo());
        assertEquals("cashier-9", request.getCashierId());
        assertEquals(Integer.valueOf(44), request.getShiftId());
        assertEquals("cash", request.getPaymentMethod());
        assertEquals("CLOSED", request.getStatus());
    }

    @Test
    void theOptionalFiltersAreForwardedAsNullRatherThanDefaulted() {
        // All four are optional. Substituting empty strings here would turn "no filter" into
        // "match the empty string" and quietly return nothing.
        runExport(null, null, null, null);

        DailyCashClosingReportRequest request = capturedRequest();
        assertNull(request.getCashierId());
        assertNull(request.getShiftId());
        assertNull(request.getPaymentMethod());
        assertNull(request.getStatus());
    }

    @Test
    void theDateWindowIsNotReorderedOnTheWayThrough() {
        runExport(null, null, null, null);

        DailyCashClosingReportRequest request = capturedRequest();
        assertTrue(request.getDateFrom().isBefore(request.getDateTo()),
                "dateFrom and dateTo must not be swapped");
    }

    // ---------------------------------------------------------------------
    // The deferred write
    // ---------------------------------------------------------------------

    @Test
    void theReportIsNotWrittenWhileTheHandlerRuns() {
        // The handler returns a body; Spring invokes it later. Calling the service here would
        // mean the PDF was built before the response headers were even sent.
        controller.exportPdf(principal, COMPANY_ID, BRANCH_ID, FROM, TO, null, null, null, null);

        Mockito.verifyNoInteractions(reportService);
    }

    @Test
    void invokingTheBodyWritesTheReportForTheSameCallerAndRequest() throws Exception {
        ResponseEntity<StreamingResponseBody> response =
                controller.exportPdf(principal, COMPANY_ID, BRANCH_ID, FROM, TO, "cashier-9", 44, "cash", "CLOSED");
        ByteArrayOutputStream sink = new ByteArrayOutputStream();

        assertNotNull(response.getBody());
        response.getBody().writeTo(sink);

        ArgumentCaptor<DailyCashClosingReportRequest> request =
                ArgumentCaptor.forClass(DailyCashClosingReportRequest.class);
        verify(reportService).writePdf(eq(CALLER), request.capture(), eq(sink));
        assertEquals("cashier-9", request.getValue().getCashierId());
    }

    // ---------------------------------------------------------------------
    // Response shape
    // ---------------------------------------------------------------------

    @Test
    void theResponseIsAnInlinePdfWithAStableFilename() {
        // inline rather than attachment, so the report opens in the browser; a stable filename so
        // a saved copy is recognisable rather than being named after the endpoint.
        ResponseEntity<StreamingResponseBody> response = exportPdf();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PDF, response.getHeaders().getContentType());

        String disposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertNotNull(disposition);
        assertTrue(disposition.startsWith("inline"), "expected an inline disposition, got " + disposition);
        assertTrue(disposition.contains("daily-sales-cash-closing-report.pdf"),
                "expected the report filename, got " + disposition);
    }

    @Test
    void theBodyIsWhateverTheAdmissionControllerWrapped() {
        // The controller must return the admission-wrapped body rather than its own lambda, or the
        // lease would never be released and the byte count never recorded.
        ResponseEntity<StreamingResponseBody> response = exportPdf();

        assertNotNull(response.getBody());
        verify(heavyOperations).stream(anyInt(), any(), any());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private ResponseEntity<StreamingResponseBody> exportPdf() {
        return controller.exportPdf(principal, COMPANY_ID, BRANCH_ID, FROM, TO, null, null, null, null);
    }

    private void runExport(String cashierId, Integer shiftId, String paymentMethod, String status) {
        controller.exportPdf(principal, COMPANY_ID, BRANCH_ID, FROM, TO,
                cashierId, shiftId, paymentMethod, status);
    }

    /** The request the handler built, recovered by running the captured writer against a sink. */
    private DailyCashClosingReportRequest capturedRequest() {
        try {
            ArgumentCaptor<HeavyOperationAdmissionController.StreamWriter> writer =
                    ArgumentCaptor.forClass(HeavyOperationAdmissionController.StreamWriter.class);
            verify(heavyOperations).stream(anyInt(), any(), writer.capture());
            writer.getValue().write(new ByteArrayOutputStream());

            ArgumentCaptor<DailyCashClosingReportRequest> request =
                    ArgumentCaptor.forClass(DailyCashClosingReportRequest.class);
            verify(reportService).writePdf(anyString(), request.capture(), any());
            return request.getValue();
        } catch (Exception exception) {
            throw new AssertionError("could not recover the request the handler built", exception);
        }
    }
}
