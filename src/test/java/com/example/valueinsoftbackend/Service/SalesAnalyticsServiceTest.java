package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbDataVisualization.Sales.DbDvCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbDataVisualization.Sales.DbDvSales;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Request.CompanySalesWindowRequest;
import com.example.valueinsoftbackend.Model.Request.SalesOfMonthRequest;
import com.example.valueinsoftbackend.Model.Request.SalesOfYearRequest;
import com.example.valueinsoftbackend.Model.Request.SalesProductsByPeriodRequest;
import com.example.valueinsoftbackend.Model.Sales.SalesProduct;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Sales reporting queries and the PDF export guard.
 *
 * <p>Two things were checked before writing these and are worth recording, because both would
 * otherwise look like gaps in this service:
 *
 * <ul>
 *   <li><b>Authorization is not missing, it is in the controller.</b> This service takes no
 *       {@code AuthorizationService} and asserts no capability, but
 *       {@code DVSalesCompanyController} calls {@code assertAuthenticatedCapability(...,
 *       "finance.report.read")} before delegating. Per the {@code @EndpointOwnership} note in
 *       BACKEND_TEST_COVERAGE_PLAN.md, that makes the controller the right place to assert it, so
 *       these tests do not.</li>
 *   <li><b>The {@code hours} window is not a SQL injection vector.</b> It reaches
 *       {@code DbDvCompany} as a bound {@code ?::interval} parameter, not string concatenation;
 *       the only interpolated part of those queries is the table name, which
 *       {@code TenantSqlIdentifiers} builds from validated positive ids.</li>
 * </ul>
 *
 * <p><b>Deliberately not covered:</b> the PDF rendering path past the row-limit guard. Everything
 * after that guard hands off to openhtmltopdf, and the HTML builder that feeds it — including
 * {@code escapeHtml}, which is the only thing standing between a product name and the generated
 * markup — is private and reachable only by running a real render. Asserting on PDF bytes would
 * be slow, font-dependent and would not actually check the escaping. That path wants an
 * integration test; the tests here stop at the guard and say so rather than implying coverage.
 */
class SalesAnalyticsServiceTest {

    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;

    private DbDvSales dbDvSales;
    private DbDvCompany dbDvCompany;
    private DbBranch dbBranch;
    private SalesAnalyticsService service;

    @BeforeEach
    void setUp() {
        dbDvSales = Mockito.mock(DbDvSales.class);
        dbDvCompany = Mockito.mock(DbDvCompany.class);
        dbBranch = Mockito.mock(DbBranch.class);
        service = new SalesAnalyticsService(dbDvSales, dbDvCompany, dbBranch, 3000);
    }

    // ---------------------------------------------------------------------
    // Tenant guards
    // ---------------------------------------------------------------------

    @Test
    void everyBranchScopedQueryRejectsANonPositiveCompanyOrBranch() {
        assertThrows(IllegalArgumentException.class, () ->
                service.getMonthlySales(monthRequest(0, BRANCH_ID, "2026-09-01")));
        assertThrows(IllegalArgumentException.class, () ->
                service.getMonthlySales(monthRequest(COMPANY_ID, 0, "2026-09-01")));
        assertThrows(IllegalArgumentException.class, () ->
                service.getYearlySales(yearRequest(0, BRANCH_ID)));
        assertThrows(IllegalArgumentException.class, () ->
                service.getYearlySales(yearRequest(COMPANY_ID, 0)));
        assertThrows(IllegalArgumentException.class, () ->
                service.getSalesProductsByPeriod(periodRequest(0, BRANCH_ID, "2026-09-01", "2026-09-30")));
        assertThrows(IllegalArgumentException.class, () ->
                service.getSalesProductsByPeriod(periodRequest(COMPANY_ID, 0, "2026-09-01", "2026-09-30")));
    }

    @Test
    void theCompanyWideQueriesValidateOnlyTheCompany() {
        // No branch id is supplied for these — the branch list is fetched from the company — so
        // there is nothing branch-shaped for a caller to get wrong.
        assertThrows(IllegalArgumentException.class, () ->
                service.getCompanySalesWindow(windowRequest(0, "-8 hours")));
        assertThrows(IllegalArgumentException.class, () ->
                service.getCompanySalesWindowPerDay(windowRequest(0, "-8 hours")));
    }

    @Test
    void theTenantGuardRunsBeforeAnyQuery() {
        assertThrows(IllegalArgumentException.class, () ->
                service.getMonthlySales(monthRequest(0, BRANCH_ID, "2026-09-01")));

        verify(dbDvSales, never()).getMonthlySales(anyInt(), anyInt(), anyString());
    }

    // ---------------------------------------------------------------------
    // Date validation and trimming
    // ---------------------------------------------------------------------

    @Test
    void aMalformedMonthIsRejectedBeforeReachingTheQuery() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.getMonthlySales(monthRequest(COMPANY_ID, BRANCH_ID, "September 2026")));

        assertEquals("INVALID_DATE", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        verify(dbDvSales, never()).getMonthlySales(anyInt(), anyInt(), anyString());
    }

    @Test
    void bothEndsOfTheProductPeriodAreValidated() {
        assertEquals("INVALID_DATE", assertThrows(ApiException.class, () ->
                service.getSalesProductsByPeriod(periodRequest(COMPANY_ID, BRANCH_ID, "oops", "2026-09-30")))
                .getCode());
        assertEquals("INVALID_DATE", assertThrows(ApiException.class, () ->
                service.getSalesProductsByPeriod(periodRequest(COMPANY_ID, BRANCH_ID, "2026-09-01", "oops")))
                .getCode());
    }

    @Test
    void dateParametersAreTrimmedBeforeTheyReachTheQuery() {
        // The parser tolerates surrounding whitespace but the query would not, so the trim is what
        // makes a padded value work rather than silently matching nothing.
        when(dbDvSales.getSalesProductsByPeriod(anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(List.of());

        service.getSalesProductsByPeriod(periodRequest(COMPANY_ID, BRANCH_ID, "  2026-09-01  ", "  2026-09-30  "));

        verify(dbDvSales).getSalesProductsByPeriod(COMPANY_ID, BRANCH_ID, "2026-09-01", "2026-09-30");
    }

    @Test
    void theMonthParameterIsAlsoTrimmed() {
        when(dbDvSales.getMonthlySales(anyInt(), anyInt(), anyString())).thenReturn(List.of());

        service.getMonthlySales(monthRequest(COMPANY_ID, BRANCH_ID, "  2026-09-01  "));

        verify(dbDvSales).getMonthlySales(COMPANY_ID, BRANCH_ID, "2026-09-01");
    }

    @Test
    void theYearlyQueryTakesAnIntegerYearAndSoNeedsNoDateParsing() {
        when(dbDvSales.getYearlySales(anyInt(), anyInt(), anyInt())).thenReturn(List.of());

        service.getYearlySales(yearRequest(COMPANY_ID, BRANCH_ID));

        // Note the argument order: company, year, branch — not company, branch, year like its two
        // siblings. Three adjacent ints in a different order from the rest of the class.
        verify(dbDvSales).getYearlySales(COMPANY_ID, 2026, BRANCH_ID);
    }

    @Test
    void queryResultsArePassedBackUntouched() {
        List<SalesProduct> rows = List.of(new SalesProduct("Widget", 3, 12, 4500));
        when(dbDvSales.getSalesProductsByPeriod(anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(rows);

        assertSame(rows, service.getSalesProductsByPeriod(
                periodRequest(COMPANY_ID, BRANCH_ID, "2026-09-01", "2026-09-30")));
    }

    // ---------------------------------------------------------------------
    // Company sales window
    // ---------------------------------------------------------------------

    @Test
    void theCompanyWindowFetchesEveryBranchThenQueriesWithTheTrimmedWindow() {
        ArrayList<Branch> branches = new ArrayList<>();
        when(dbBranch.getBranchByCompanyId(COMPANY_ID)).thenReturn(branches);
        when(dbDvCompany.getShiftTotalAndIncomeOfAllBranches(anyInt(), any(), anyString()))
                .thenReturn(List.of());

        service.getCompanySalesWindow(windowRequest(COMPANY_ID, "  -8 hours  "));

        verify(dbBranch).getBranchByCompanyId(COMPANY_ID);
        verify(dbDvCompany).getShiftTotalAndIncomeOfAllBranches(eq(COMPANY_ID), any(), eq("-8 hours"));
    }

    @Test
    void thePerDayWindowUsesTheSameBranchListAndWindow() {
        when(dbBranch.getBranchByCompanyId(COMPANY_ID)).thenReturn(new ArrayList<>());
        when(dbDvCompany.getShiftTotalAndIncomeOfAllBranchesPerDay(anyInt(), any(), anyString()))
                .thenReturn(List.of());

        service.getCompanySalesWindowPerDay(windowRequest(COMPANY_ID, "  -8 hours  "));

        verify(dbBranch).getBranchByCompanyId(COMPANY_ID);
        verify(dbDvCompany).getShiftTotalAndIncomeOfAllBranchesPerDay(eq(COMPANY_ID), any(), eq("-8 hours"));
    }

    @Test
    void theWindowStringIsNotValidatedBeforeItReachesThePostgresIntervalCast() {
        // Recorded, not endorsed. `hours` is bound as a parameter so there is no injection risk,
        // but nothing checks it parses as an interval. A value Postgres cannot cast produces a
        // driver error and a 500, where every other malformed input on this service returns a
        // coded 400 — compare the INVALID_DATE handling above. A cheap fix would be the same
        // treatment the date fields already get.
        when(dbBranch.getBranchByCompanyId(COMPANY_ID)).thenReturn(new ArrayList<>());
        when(dbDvCompany.getShiftTotalAndIncomeOfAllBranches(anyInt(), any(), anyString()))
                .thenReturn(List.of());

        service.getCompanySalesWindow(windowRequest(COMPANY_ID, "not-an-interval"));

        verify(dbDvCompany).getShiftTotalAndIncomeOfAllBranches(COMPANY_ID, new ArrayList<>(), "not-an-interval");
    }

    // ---------------------------------------------------------------------
    // The PDF row limit
    // ---------------------------------------------------------------------

    @Test
    void aPdfExportOverTheRowLimitIsRefusedBeforeAnyRendering() {
        // The guard exists because the renderer holds the whole document in memory; a wide date
        // range on a busy branch is what would otherwise take the process down.
        SalesAnalyticsService smallLimit = new SalesAnalyticsService(dbDvSales, dbDvCompany, dbBranch, 100);
        when(dbDvSales.getSalesProductsByPeriod(anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(rows(101));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ApiException exception = assertThrows(ApiException.class, () ->
                smallLimit.writeSalesProductsPdf(
                        periodRequest(COMPANY_ID, BRANCH_ID, "2026-09-01", "2026-09-30"), out));

        assertEquals("SALES_PRODUCTS_PDF_LIMIT_EXCEEDED", exception.getCode());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, exception.getStatus());
        assertEquals(0, out.size(), "nothing should be written to the stream before the refusal");
    }

    @Test
    void theRefusalTellsTheCallerWhatTheLimitIs() {
        // Without the number the caller cannot tell how much to narrow the range by.
        SalesAnalyticsService smallLimit = new SalesAnalyticsService(dbDvSales, dbDvCompany, dbBranch, 100);
        when(dbDvSales.getSalesProductsByPeriod(anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(rows(101));

        ApiException exception = assertThrows(ApiException.class, () ->
                smallLimit.writeSalesProductsPdf(
                        periodRequest(COMPANY_ID, BRANCH_ID, "2026-09-01", "2026-09-30"),
                        new ByteArrayOutputStream()));

        assertTrue(exception.getMessage().contains("100"));
    }

    @Test
    void theExportRunsTheSameValidationAsThePlainQuery() {
        // writeSalesProductsPdf delegates to getSalesProductsByPeriod, so a bad date is refused
        // with INVALID_DATE rather than producing an empty PDF.
        assertEquals("INVALID_DATE", assertThrows(ApiException.class, () ->
                service.writeSalesProductsPdf(
                        periodRequest(COMPANY_ID, BRANCH_ID, "oops", "2026-09-30"),
                        new ByteArrayOutputStream()))
                .getCode());
    }

    @Test
    void aConfiguredRowLimitBelowOneHundredIsFlooredAtOneHundred() {
        // Math.max(configured, 100) in the constructor, so a misconfiguration that would otherwise
        // make PDF export useless is ignored. The refusal message carries the *effective* limit,
        // which is what lets this be observed from outside: a service configured at 10 that
        // refuses 101 rows and says "100" proves the floor applied rather than the configured
        // value. Note it is a floor only — nothing caps how high the limit can be set.
        for (int configured : new int[]{10, 0, -50}) {
            DbDvSales sales = Mockito.mock(DbDvSales.class);
            when(sales.getSalesProductsByPeriod(anyInt(), anyInt(), anyString(), anyString()))
                    .thenReturn(rows(101));
            SalesAnalyticsService floored =
                    new SalesAnalyticsService(sales, dbDvCompany, dbBranch, configured);

            ApiException exception = assertThrows(ApiException.class, () ->
                            floored.writeSalesProductsPdf(
                                    periodRequest(COMPANY_ID, BRANCH_ID, "2026-09-01", "2026-09-30"),
                                    new ByteArrayOutputStream()),
                    "101 rows should exceed the floored limit when configured at " + configured);

            assertEquals("SALES_PRODUCTS_PDF_LIMIT_EXCEEDED", exception.getCode());
            assertTrue(exception.getMessage().contains("100"),
                    "the effective limit should be the floor of 100, not the configured " + configured);
        }
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private List<SalesProduct> rows(int count) {
        List<SalesProduct> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(new SalesProduct("Widget " + i, 1, 1, 100));
        }
        return rows;
    }

    private SalesOfMonthRequest monthRequest(int companyId, int branchId, String currentMonth) {
        SalesOfMonthRequest request = new SalesOfMonthRequest();
        request.setCompanyId(companyId);
        request.setBranchId(branchId);
        request.setCurrentMonth(currentMonth);
        return request;
    }

    private SalesOfYearRequest yearRequest(int companyId, int branchId) {
        SalesOfYearRequest request = new SalesOfYearRequest();
        request.setCompanyId(companyId);
        request.setBranchId(branchId);
        request.setYear(2026);
        return request;
    }

    private SalesProductsByPeriodRequest periodRequest(int companyId, int branchId,
                                                       String startTime, String endTime) {
        SalesProductsByPeriodRequest request = new SalesProductsByPeriodRequest();
        request.setCompanyId(companyId);
        request.setBranchId(branchId);
        request.setStartTime(startTime);
        request.setEndTime(endTime);
        return request;
    }

    private CompanySalesWindowRequest windowRequest(int companyId, String hours) {
        CompanySalesWindowRequest request = new CompanySalesWindowRequest();
        request.setCompanyId(companyId);
        request.setHours(hours);
        return request;
    }
}
