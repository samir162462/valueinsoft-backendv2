package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.CreateReceipt;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.ReceiptSnapshot;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayReceiptResponse;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Service.StorageService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

class BillingInstaPayReceiptServiceTest {

    private DbBillingTopUpReceipts receipts;
    private DbBillingWriteModels billingWrites;
    private DbCompany dbCompany;
    private DbCompanySubscriptionOperations companyOperations;
    private BillingAccountService billingAccountService;
    private AuthorizationService authorizationService;
    private StorageService storageService;
    private BillingInstaPayReceiptService service;

    @BeforeEach
    void setUp() {
        receipts = mock(DbBillingTopUpReceipts.class);
        billingWrites = mock(DbBillingWriteModels.class);
        dbCompany = mock(DbCompany.class);
        companyOperations = mock(DbCompanySubscriptionOperations.class);
        billingAccountService = mock(BillingAccountService.class);
        authorizationService = mock(AuthorizationService.class);
        storageService = mock(StorageService.class);
        service = new BillingInstaPayReceiptService(
                receipts,
                billingWrites,
                dbCompany,
                companyOperations,
                billingAccountService,
                authorizationService,
                storageService,
                new ObjectMapper(),
                mock(BillingInstaPayMetrics.class)
        );

        when(companyOperations.branchBelongsToCompany(42, 9)).thenReturn(true);
        when(dbCompany.getCompanyById(42)).thenReturn(mock(Company.class));
        when(billingAccountService.ensureBillingAccount(any(Company.class))).thenReturn(77L);
        when(billingWrites.createInvoice(
                anyLong(), anyString(), anyString(), anyString(), any(), any(), any(), any(),
                anyString(), anyString(), anyString()
        )).thenReturn(88L);
        when(billingWrites.createPaymentAttempt(
                anyLong(), anyInt(), anyInt(), anyString(), anyString(), anyString(), anyString(),
                any(), anyString(), anyString(), anyString(), anyString(), anyString()
        )).thenReturn(89L);
        when(receipts.create(any(CreateReceipt.class))).thenAnswer(invocation -> snapshot(invocation.getArgument(0)));
    }

    @Test
    void matchedAmountCreatesPendingReconciliationEvidenceWithoutCreditingBalance() throws IOException {
        BillingInstaPayReceiptResponse response = service.submit(
                "owner@example.com",
                42,
                9,
                new BigDecimal("1250"),
                new BigDecimal("1250.00"),
                new BigDecimal("94.127"),
                "IPN-123",
                "instapay-key-1",
                "August subscription",
                pngReceipt()
        );

        assertEquals("AMOUNT_MATCHED", response.ocrStatus());
        assertEquals("PENDING", response.reconciliationStatus());
        assertEquals(new BigDecimal("1250.00"), response.expectedAmount());
        assertEquals(new BigDecimal("94.13"), response.ocrConfidence());
        assertFalse(response.idempotentReplay());

        ArgumentCaptor<CreateReceipt> receipt = ArgumentCaptor.forClass(CreateReceipt.class);
        verify(receipts).create(receipt.capture());
        assertEquals("AMOUNT_MATCHED", receipt.getValue().ocrStatus());
        assertEquals("tesseract.js-client", receipt.getValue().ocrEngine());
        verify(billingWrites).createPaymentAttempt(
                eq(88L), eq(42), eq(9), eq("instapay-key-1"), eq("INSTAPAY"), anyString(),
                eq("PENDING_RECONCILIATION"), eq(new BigDecimal("1250.00")), eq("EGP"),
                eq("IPN-123"), anyString(), eq("{}"), anyString()
        );
        verify(storageService).uploadFile(anyString(), any(InputStream.class), anyLong(), eq("image/png"));
    }

    @Test
    void serverRecomputesMismatchInsteadOfTrustingClientOcrState() throws IOException {
        BillingInstaPayReceiptResponse response = service.submit(
                "owner@example.com",
                42,
                9,
                new BigDecimal("1000"),
                new BigDecimal("975"),
                new BigDecimal("88"),
                null,
                "instapay-key-2",
                null,
                pngReceipt()
        );

        assertEquals("AMOUNT_MISMATCH", response.ocrStatus());
        ArgumentCaptor<CreateReceipt> receipt = ArgumentCaptor.forClass(CreateReceipt.class);
        verify(receipts).create(receipt.capture());
        assertEquals("AMOUNT_MISMATCH", receipt.getValue().ocrStatus());
        assertEquals(new BigDecimal("975.00"), receipt.getValue().extractedAmount());
    }

    @Test
    void duplicateScreenshotIsRejectedBeforeInvoiceCreation() throws IOException {
        when(receipts.fileHashExists(anyString())).thenReturn(true);

        ApiException error = assertThrows(ApiException.class, () -> service.submit(
                "owner@example.com",
                42,
                9,
                new BigDecimal("1000"),
                new BigDecimal("1000"),
                new BigDecimal("90"),
                null,
                "instapay-key-3",
                null,
                pngReceipt()
        ));

        assertEquals("BILLING_INSTAPAY_RECEIPT_ALREADY_USED", error.getCode());
        verify(billingWrites, never()).createInvoice(
                anyLong(), anyString(), anyString(), anyString(), any(), any(), any(), any(),
                anyString(), anyString(), anyString()
        );
        verify(storageService, never()).uploadFile(anyString(), any(InputStream.class), anyLong(), anyString());
    }

    @Test
    void branchOutsideAuthenticatedCompanyIsRejectedBeforeMoneyRecordsOrStorage() throws IOException {
        when(companyOperations.branchBelongsToCompany(42, 9)).thenReturn(false);

        ApiException error = assertThrows(ApiException.class, () -> service.submit(
                "owner@example.com",
                42,
                9,
                new BigDecimal("1000"),
                new BigDecimal("1000"),
                new BigDecimal("90"),
                null,
                "instapay-cross-tenant",
                null,
                pngReceipt()
        ));

        assertEquals("BILLING_TOPUP_BRANCH_INVALID", error.getCode());
        verify(authorizationService).assertAuthenticatedCapability(
                "owner@example.com", 42, 9, "company.settings.edit");
        verify(billingWrites, never()).createInvoice(
                anyLong(), anyString(), anyString(), anyString(), any(), any(), any(), any(),
                anyString(), anyString(), anyString()
        );
        verify(storageService, never()).uploadFile(anyString(), any(InputStream.class), anyLong(), anyString());
    }

    private MockMultipartFile pngReceipt() throws IOException {
        BufferedImage image = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return new MockMultipartFile("file", "instapay.png", "image/png", bytes.toByteArray());
    }

    private ReceiptSnapshot snapshot(CreateReceipt command) {
        return new ReceiptSnapshot(
                90L,
                command.companyId(),
                command.branchId(),
                command.billingAccountId(),
                command.billingInvoiceId(),
                command.billingPaymentAttemptId(),
                command.expectedAmount(),
                command.extractedAmount(),
                command.currencyCode(),
                command.ocrStatus(),
                command.ocrConfidence(),
                command.receiptReference(),
                "PENDING",
                command.fileKey(),
                command.fileSha256(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                Instant.parse("2026-08-09T16:00:00Z")
        );
    }
}
