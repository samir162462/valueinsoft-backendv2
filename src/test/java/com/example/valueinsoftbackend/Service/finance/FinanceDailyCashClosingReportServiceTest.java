package com.example.valueinsoftbackend.Service.finance;

import com.example.valueinsoftbackend.DatabaseRequests.DbFinanceDailyCashClosingReport;
import com.example.valueinsoftbackend.Model.Finance.DailyCashClosingPaymentBreakdownRow;
import com.example.valueinsoftbackend.Model.Finance.DailyCashClosingSummary;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class FinanceDailyCashClosingReportServiceTest {
    @Test
    void unfilteredClosingReportRendersAsPdf() throws Exception {
        var db = mock(DbFinanceDailyCashClosingReport.class);
        var service = new FinanceDailyCashClosingReportService(db, mock(AuthorizationService.class), 5000);
        var day = java.time.LocalDate.of(2026, 12, 23);
        var request = new com.example.valueinsoftbackend.Model.Request.Finance.DailyCashClosingReportRequest(
                1, 2, day, day, null, null, null, null);
        org.mockito.Mockito.when(db.branchBelongsToCompany(1, 2)).thenReturn(true);
        org.mockito.Mockito.when(db.fetchHeader(request)).thenReturn(
                new com.example.valueinsoftbackend.Model.Finance.DailyCashClosingHeader("A & B", "Main", null, null));
        org.mockito.Mockito.when(db.fetchSalesTotals(request)).thenReturn(
                new DbFinanceDailyCashClosingReport.SalesTotals(0, zero(), zero(), zero(), zero(), 0));
        org.mockito.Mockito.when(db.fetchShiftTotals(request)).thenReturn(
                new DbFinanceDailyCashClosingReport.ShiftTotals(zero(), zero(), zero(), zero(), 0));
        var out = new java.io.ByteArrayOutputStream();
        service.writePdf("manager", request, out);
        try (var doc = org.apache.pdfbox.pdmodel.PDDocument.load(out.toByteArray())) {
            var text = new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
            org.junit.jupiter.api.Assertions.assertTrue(text.contains("A & B"));
        }
    }


    @Test
    void sharedClassifierPreservesKnownPaymentBreakdownTotals() {
        FinanceDailyCashClosingReportService service = new FinanceDailyCashClosingReportService(
                mock(DbFinanceDailyCashClosingReport.class), mock(AuthorizationService.class), 5000);
        ArrayList<DailyCashClosingPaymentBreakdownRow> payments = new ArrayList<>();
        payments.add(row("Dirict", "10"));
        payments.add(row("CREDIT", "20"));
        payments.add(row("Visa", "30"));
        payments.add(row("Vodafone Cash", "40"));
        payments.add(row("مباشر", "50"));
        payments.add(row("Unknown", "60"));

        DailyCashClosingSummary summary = ReflectionTestUtils.invokeMethod(
                service,
                "buildSummary",
                new DbFinanceDailyCashClosingReport.SalesTotals(0, zero(), zero(), zero(), zero(), 0),
                new DbFinanceDailyCashClosingReport.ShiftTotals(zero(), zero(), zero(), zero(), 0),
                payments,
                new ArrayList<>(),
                zero());

        assertEquals(0, new BigDecimal("60.00").compareTo(summary.getCashSales()));
        assertEquals(0, new BigDecimal("30.00").compareTo(summary.getCardSales()));
        assertEquals(0, new BigDecimal("40.00").compareTo(summary.getWalletSales()));
        assertEquals(0, new BigDecimal("20.00").compareTo(summary.getCreditSales()));
    }

    @Test
    void cashReceiptsAndRefundsAreEachCountedOnce() {
        var service = new FinanceDailyCashClosingReportService(
                mock(DbFinanceDailyCashClosingReport.class), mock(AuthorizationService.class), 5000);
        var payments = new ArrayList<DailyCashClosingPaymentBreakdownRow>();
        payments.add(row("Dirict", "100"));
        var movements = new ArrayList<com.example.valueinsoftbackend.Model.Finance.DailyCashClosingCashMovementRow>();
        java.util.Map.of("OPENING_FLOAT", 4500, "CASH_SALE", 2200, "CASH_REFUND", 2100,
                "PAID_IN", 50, "PAID_OUT", 20, "CLOSE_COUNT", 4625).forEach((type, amount) ->
                movements.add(new com.example.valueinsoftbackend.Model.Finance.DailyCashClosingCashMovementRow(
                        type, 1, BigDecimal.valueOf(amount))));
        DailyCashClosingSummary summary = ReflectionTestUtils.invokeMethod(service, "buildSummary",
                new DbFinanceDailyCashClosingReport.SalesTotals(4, BigDecimal.valueOf(2200), zero(),
                        BigDecimal.valueOf(2100), BigDecimal.valueOf(100), 4),
                new DbFinanceDailyCashClosingReport.ShiftTotals(zero(), zero(), zero(), zero(), 6),
                payments, movements, zero());
        assertEquals(new BigDecimal("4630.00"), summary.getExpectedCash());
        assertEquals(new BigDecimal("-5.00"), summary.getCashDifference());
        assertEquals(new BigDecimal("100.00"), summary.getNetSales());
    }

    private static DailyCashClosingPaymentBreakdownRow row(String method, String net) {
        BigDecimal amount = new BigDecimal(net);
        return new DailyCashClosingPaymentBreakdownRow(method, 1, amount, zero(), zero(), amount);
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO;
    }
}
