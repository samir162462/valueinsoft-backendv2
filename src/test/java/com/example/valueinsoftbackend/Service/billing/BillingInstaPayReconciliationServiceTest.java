package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.ReceiptSnapshot;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.ReceiptReviewPage;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.BillingBalanceCreditResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionResponse;
import com.example.valueinsoftbackend.Service.StorageService;
import com.example.valueinsoftbackend.Service.platform.PlatformAuthorizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BillingInstaPayReconciliationServiceTest {

    private DbBillingTopUpReceipts receipts;
    private DbBillingWriteModels billingWrites;
    private BillingBalanceService balanceService;
    private PlatformAuthorizationService platformAuthorizationService;
    private BillingInstaPayMetrics metrics;
    private BillingInstaPayReconciliationService service;

    @BeforeEach
    void setUp() {
        receipts = mock(DbBillingTopUpReceipts.class);
        billingWrites = mock(DbBillingWriteModels.class);
        balanceService = mock(BillingBalanceService.class);
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        metrics = mock(BillingInstaPayMetrics.class);
        service = new BillingInstaPayReconciliationService(
                receipts,
                billingWrites,
                balanceService,
                mock(StorageService.class),
                platformAuthorizationService,
                new ObjectMapper(),
                metrics
        );
    }

    @Test
    void approvalCreatesOneSettlementAndCreditsBalance() {
        ReceiptSnapshot pending = receipt("PENDING", "AMOUNT_MATCHED", null, null, null, null, null);
        ReceiptSnapshot approved = receipt("APPROVED", "AMOUNT_MATCHED", new BigDecimal("1250.00"),
                "BANK-998877", 501L, 502L, 503L);
        when(receipts.lockById(90L)).thenReturn(pending);
        when(billingWrites.findInvoiceSourceType(88L)).thenReturn(BillingBalanceTopUpService.TOP_UP_SOURCE_TYPE);
        when(billingWrites.createBillingPayment(
                eq(42), eq(77L), eq("INSTAPAY"), eq("INSTAPAY"), eq(new BigDecimal("1250.00")),
                eq("EGP"), eq("ALLOCATED"), eq("BANK-998877"), eq("instapay-receipt:90"), anyString()
        )).thenReturn(501L);
        when(billingWrites.createBillingPaymentAllocation(501L, 88L, new BigDecimal("1250.00"), "EGP"))
                .thenReturn(502L);
        when(billingWrites.completePaymentAttempt(
                eq("INSTAPAY"), eq("INSTAPAY-88"), eq("SUCCEEDED"), anyString(),
                eq("BANK-998877"), eq(null), eq(null)
        )).thenReturn(1);
        when(balanceService.creditBalance(eq(42), any(), eq("admin@example.com"))).thenReturn(
                new BillingBalanceCreditResponse(
                        42, 77L, 503L, new BigDecimal("1250.00"), "EGP",
                        BigDecimal.ZERO, new BigDecimal("1250.00"), "BANK_TRANSFER_TOP_UP",
                        "CUSTOMER_PREPAYMENT", "instapay:BANK-998877", "APPROVED"
                )
        );
        when(receipts.approve(
                eq(90L), eq(new BigDecimal("1250.00")), eq("BANK-998877"), eq(501L), eq(502L),
                eq(503L), eq("admin@example.com"), eq(null)
        )).thenReturn(approved);

        DecisionResponse response = service.decideForAuthenticatedUser(
                "admin@example.com",
                90L,
                new DecisionRequest("APPROVE", new BigDecimal("1250"), "BANK-998877", null)
        );

        assertEquals("APPROVED", response.reconciliationStatus());
        assertEquals(503L, response.billingAccountLedgerId());
        verify(platformAuthorizationService).requirePlatformCapability("admin@example.com", "platform.admin.write");
        verify(metrics).decisionApplied("APPROVE", false);
        verify(balanceService).creditBalance(eq(42), any(), eq("admin@example.com"));
        verify(billingWrites).updateInvoicePaymentProjection(
                eq(88L), eq("paid"), eq(new BigDecimal("1250.00")), eq(new BigDecimal("0.00")),
                any(Instant.class), anyString()
        );
    }

    @Test
    void rejectionClosesAttemptWithoutBalanceCredit() {
        ReceiptSnapshot pending = receipt("PENDING", "AMOUNT_MISMATCH", null, null, null, null, null);
        ReceiptSnapshot rejected = receipt("REJECTED", "AMOUNT_MISMATCH", null, null, null, null, null);
        when(receipts.lockById(90L)).thenReturn(pending);
        when(billingWrites.completePaymentAttempt(
                eq("INSTAPAY"), eq("INSTAPAY-88"), eq("FAILED"), anyString(),
                eq(null), eq("INSTAPAY_RECEIPT_REJECTED"), eq("Not found in bank statement")
        )).thenReturn(1);
        when(receipts.reject(90L, "admin@example.com", "Not found in bank statement")).thenReturn(rejected);

        DecisionResponse response = service.decideForAuthenticatedUser(
                "admin@example.com",
                90L,
                new DecisionRequest("REJECT", null, null, "Not found in bank statement")
        );

        assertEquals("REJECTED", response.reconciliationStatus());
        verify(platformAuthorizationService).requirePlatformCapability("admin@example.com", "platform.admin.write");
        verify(metrics).decisionApplied("REJECT", false);
        verify(balanceService, never()).creditBalance(anyInt(), any(), anyString());
        verify(billingWrites).updateInvoicePaymentProjection(
                eq(88L), eq("void"), eq(new BigDecimal("0.00")), eq(new BigDecimal("0.00")),
                eq(null), anyString()
        );
    }

    @Test
    void ocrMismatchRequiresDocumentedOverrideBeforeApproval() {
        when(receipts.lockById(90L)).thenReturn(
                receipt("PENDING", "AMOUNT_MISMATCH", null, null, null, null, null));

        ApiException error = assertThrows(ApiException.class, () -> service.decideForAuthenticatedUser(
                "admin@example.com",
                90L,
                new DecisionRequest("APPROVE", new BigDecimal("1250"), "BANK-998877", null)
        ));

        assertEquals("BILLING_INSTAPAY_OVERRIDE_NOTE_REQUIRED", error.getCode());
        verify(billingWrites, never()).createBillingPayment(
                any(Integer.class), anyLong(), anyString(), anyString(), any(), anyString(),
                anyString(), anyString(), anyString(), anyString()
        );
    }

    @Test
    void pendingReviewQueueRequiresReadCapabilityAndUpdatesBacklogMetric() {
        when(receipts.findForReview("PENDING", 42, 20, 0))
                .thenReturn(new ReceiptReviewPage(List.of(), 7));

        var response = service.findForAuthenticatedUser("reviewer@example.com", "pending", 42, 1, 20);

        assertEquals(7, response.totalItems());
        verify(platformAuthorizationService).requirePlatformCapability(
                "reviewer@example.com", "platform.billing.read");
        verify(metrics).reviewQueueObserved("PENDING", 7);
    }

    private ReceiptSnapshot receipt(String status,
                                    String ocrStatus,
                                    BigDecimal verifiedAmount,
                                    String bankReference,
                                    Long paymentId,
                                    Long allocationId,
                                    Long ledgerId) {
        Instant reconciledAt = "PENDING".equals(status) ? null : Instant.parse("2026-08-09T17:00:00Z");
        return new ReceiptSnapshot(
                90L,
                42,
                9,
                77L,
                88L,
                89L,
                new BigDecimal("1250.00"),
                "AMOUNT_MISMATCH".equals(ocrStatus) ? new BigDecimal("975.00") : new BigDecimal("1250.00"),
                "EGP",
                ocrStatus,
                new BigDecimal("94.00"),
                "USER-REF",
                status,
                "billing/instapay/42/receipt.png",
                "abc123",
                verifiedAmount,
                bankReference,
                paymentId,
                allocationId,
                ledgerId,
                reconciledAt == null ? null : "admin@example.com",
                reconciledAt,
                reconciledAt == null ? null : "reviewed",
                Instant.parse("2026-08-09T16:00:00Z")
        );
    }
}
