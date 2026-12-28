package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbMoney.DBMSupplierReceipt;
import com.example.valueinsoftbackend.Model.Finance.FinancePostingRequestItem;
import com.example.valueinsoftbackend.Model.Request.SupplierReceiptCreateRequest;
import com.example.valueinsoftbackend.Model.Sales.SupplierReceipt;
import com.example.valueinsoftbackend.Model.Response.SupplierReceiptsPageResponse;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import com.example.valueinsoftbackend.Service.openitems.ApOpenItemService;
import com.example.valueinsoftbackend.Model.OpenItems.OpenItemsWriteModels;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class SupplierReceiptServiceTest {

    private static final int COMPANY_ID = 1095;
    private static final int BRANCH_ID = 1074;
    private static final UUID POSTING_REQUEST_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID JOURNAL_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    private DBMSupplierReceipt supplierReceiptRepository;
    private FinanceOperationalPostingService financeOperationalPostingService;
    private SupplierReceiptService supplierReceiptService;
    private ApOpenItemService apOpenItemService;

    @BeforeEach
    void setUp() {
        supplierReceiptRepository = Mockito.mock(DBMSupplierReceipt.class);
        financeOperationalPostingService = Mockito.mock(FinanceOperationalPostingService.class);
        apOpenItemService = Mockito.mock(ApOpenItemService.class);
        when(apOpenItemService.purchaseRemaining(COMPANY_ID, BRANCH_ID, 88, 7001)).thenReturn(BigDecimal.ZERO);
        when(apOpenItemService.companyCurrency(COMPANY_ID)).thenReturn("EGP");
        when(apOpenItemService.allocateReceipt(eq(COMPANY_ID), eq(BRANCH_ID), eq(88), eq(91), any(), eq("sam")))
                .thenReturn(new OpenItemsWriteModels.AllocationResult(
                        91, BigDecimal.valueOf(500), BigDecimal.ZERO, java.util.List.of(), false));
        supplierReceiptService = new SupplierReceiptService(
                supplierReceiptRepository, financeOperationalPostingService, apOpenItemService);
    }

    @Test
    void addSupplierReceiptReturnsPostingMetadataWhenPostingRequestIsCreated() {
        SupplierReceiptCreateRequest request = buildRequest();
        SupplierReceipt created = createdReceipt();
        when(supplierReceiptRepository.createSupplierReceipt(eq(COMPANY_ID), any(SupplierReceipt.class))).thenReturn(created);
        when(financeOperationalPostingService.enqueueSupplierPayment(eq(COMPANY_ID), eq(created)))
                .thenReturn(postingRequest("pending", null));

        SupplierReceipt response = supplierReceiptService.addSupplierReceipt(COMPANY_ID, request);

        assertEquals(91, response.getSrId());
        assertEquals("pending", response.getPostingStatus());
        assertEquals(POSTING_REQUEST_ID, response.getPostingRequestId());
        assertEquals(JOURNAL_ID, response.getJournalId());
    }

    @Test
    void addSupplierReceiptReturnsFailedPostingMetadataWhenPostingEnqueueFails() {
        SupplierReceiptCreateRequest request = buildRequest();
        SupplierReceipt created = createdReceipt();
        when(supplierReceiptRepository.createSupplierReceipt(eq(COMPANY_ID), any(SupplierReceipt.class))).thenReturn(created);
        when(financeOperationalPostingService.enqueueSupplierPayment(eq(COMPANY_ID), eq(created)))
                .thenThrow(new RuntimeException("No open fiscal period"));

        SupplierReceipt response = supplierReceiptService.addSupplierReceipt(COMPANY_ID, request);

        assertEquals(91, response.getSrId());
        assertEquals("failed", response.getPostingStatus());
        assertEquals("No open fiscal period", response.getPostingFailureReason());
    }

    @Test
    void receiptPageClampsToTwoHundredAndPreservesExactTotals() {
        SupplierReceipt row = createdReceipt();
        when(supplierReceiptRepository.findSupplierReceiptsPage(
                COMPANY_ID, 88, null, null, null, 201)).thenReturn(List.of(row));
        when(supplierReceiptRepository.getSupplierReceiptTotals(COMPANY_ID, 88, null))
                .thenReturn(new DBMSupplierReceipt.SupplierReceiptTotals(321, BigDecimal.valueOf(9000)));

        SupplierReceiptsPageResponse page = supplierReceiptService.getSupplierReceiptsPage(
                COMPANY_ID, 88, null, null, null, 9_999);

        assertEquals(200, page.pageSize());
        assertEquals(321, page.totalCount());
        assertEquals(BigDecimal.valueOf(9000), page.totalAmount());
        assertEquals(List.of(row), page.items());
        verify(supplierReceiptRepository).findSupplierReceiptsPage(
                COMPANY_ID, 88, null, null, null, 201);
    }

    @Test
    void legacyReceiptListUsesTheBoundedPage() {
        when(supplierReceiptRepository.findSupplierReceiptsPage(
                COMPANY_ID, 88, null, null, null, 201)).thenReturn(List.of());
        when(supplierReceiptRepository.getSupplierReceiptTotals(COMPANY_ID, 88, null))
                .thenReturn(new DBMSupplierReceipt.SupplierReceiptTotals(0, BigDecimal.ZERO));

        assertEquals(List.of(), supplierReceiptService.getSupplierReceipts(COMPANY_ID, 88, null));
        verify(supplierReceiptRepository).findSupplierReceiptsPage(
                COMPANY_ID, 88, null, null, null, 201);
    }

    @Test
    void duplicateKeyStopsBeforeCreatingAnotherReceipt() {
        SupplierReceiptCreateRequest request = buildRequest();
        request.setIdempotencyKey(" retry ");
        when(supplierReceiptRepository.claimPayment(COMPANY_ID, BRANCH_ID, 88, "retry")).thenReturn(false);
        org.junit.jupiter.api.Assertions.assertThrows(com.example.valueinsoftbackend.ExceptionPack.ApiException.class,
                () -> supplierReceiptService.addSupplierReceipt(COMPANY_ID, request));
        verify(supplierReceiptRepository).claimPayment(COMPANY_ID, BRANCH_ID, 88, "retry");
        verify(supplierReceiptRepository, Mockito.never()).createSupplierReceipt(eq(COMPANY_ID), any());
    }

    private SupplierReceiptCreateRequest buildRequest() {
        SupplierReceiptCreateRequest request = new SupplierReceiptCreateRequest();
        request.setTransId(7001);
        request.setAmountPaid(BigDecimal.valueOf(500));
        request.setRemainingAmount(BigDecimal.ZERO);
        request.setUserRecived("sam");
        request.setSupplierId(88);
        request.setType("ReceiveVMoney");
        request.setBranchId(BRANCH_ID);
        return request;
    }

    private SupplierReceipt createdReceipt() {
        return new SupplierReceipt(
                91,
                7001,
                BigDecimal.valueOf(500),
                BigDecimal.ZERO,
                Timestamp.valueOf("2026-07-11 16:10:00"),
                "sam",
                88,
                "ReceiveVMoney",
                BRANCH_ID
        );
    }

    private FinancePostingRequestItem postingRequest(String status, String lastError) {
        FinancePostingRequestItem item = new FinancePostingRequestItem();
        item.setPostingRequestId(POSTING_REQUEST_ID);
        item.setCompanyId(COMPANY_ID);
        item.setBranchId(BRANCH_ID);
        item.setSourceModule("payment");
        item.setSourceType("supplier_payment");
        item.setSourceId("supplier-receipt-91");
        item.setPostingDate(LocalDate.of(2026, 7, 11));
        item.setStatus(status);
        item.setJournalEntryId(JOURNAL_ID);
        item.setLastError(lastError);
        item.setCreatedAt(Instant.parse("2026-07-11T13:10:00Z"));
        assertNotNull(item.getPostingRequestId());
        return item;
    }
}
