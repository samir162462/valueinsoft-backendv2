package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import com.example.valueinsoftbackend.Service.openitems.ApOpenItemService;
import com.example.valueinsoftbackend.Model.OpenItems.OpenItemsWriteModels;
import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.DatabaseRequests.DbMoney.DBMSupplierReceipt;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Finance.FinancePostingRequestItem;
import com.example.valueinsoftbackend.Model.Request.SupplierReceiptCreateRequest;
import com.example.valueinsoftbackend.Model.Sales.SupplierReceipt;
import com.example.valueinsoftbackend.Model.Response.SupplierReceiptsPageResponse;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.math.BigDecimal;
import java.util.List;
import java.time.Instant;

@Service
@Slf4j
public class SupplierReceiptService {

    private static final int DEFAULT_HISTORY_PAGE_SIZE = 50;
    private static final int MAX_HISTORY_PAGE_SIZE = 200;

    private final DBMSupplierReceipt supplierReceiptRepository;
    private final FinanceOperationalPostingService financeOperationalPostingService;
    private final ApOpenItemService apOpenItemService;

    public SupplierReceiptService(DBMSupplierReceipt supplierReceiptRepository,
                                  FinanceOperationalPostingService financeOperationalPostingService,
                                  ApOpenItemService apOpenItemService) {
        this.supplierReceiptRepository = supplierReceiptRepository;
        this.financeOperationalPostingService = financeOperationalPostingService;
        this.apOpenItemService = apOpenItemService;
    }

    public List<Integer> companyBranches(int companyId) {
        return supplierReceiptRepository.companyBranches(companyId);
    }

    public List<SupplierReceipt> getSupplierReceipts(int companyId, int supplierId, Integer branchId) {
        return getSupplierReceiptsPage(
                companyId, supplierId, branchId, null, null, MAX_HISTORY_PAGE_SIZE).items();
    }

    public SupplierReceiptsPageResponse getSupplierReceiptsPage(int companyId,
                                                                int supplierId, Integer branchId,
                                                                Instant beforeTime,
                                                                Integer beforeId,
                                                                Integer size) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(supplierId, "supplierId");
        if ((beforeTime == null) != (beforeId == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SUPPLIER_RECEIPT_CURSOR",
                    "beforeTime and beforeId must be provided together");
        }
        int pageSize = size == null ? DEFAULT_HISTORY_PAGE_SIZE : Math.max(1, Math.min(size, MAX_HISTORY_PAGE_SIZE));
        Timestamp cursorTime = beforeTime == null ? null : Timestamp.from(beforeTime);
        List<SupplierReceipt> rows = supplierReceiptRepository.findSupplierReceiptsPage(
                companyId, supplierId, branchId, cursorTime, beforeId, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        List<SupplierReceipt> items = List.copyOf(hasMore ? rows.subList(0, pageSize) : rows);
        SupplierReceipt last = items.isEmpty() ? null : items.get(items.size() - 1);
        DBMSupplierReceipt.SupplierReceiptTotals totals =
                supplierReceiptRepository.getSupplierReceiptTotals(companyId, supplierId, branchId);
        return new SupplierReceiptsPageResponse(
                items,
                hasMore ? last.getReceiptTime().toInstant() : null,
                hasMore ? last.getSrId() : null,
                hasMore,
                pageSize,
                totals == null ? 0L : totals.count(),
                totals == null || totals.amount() == null ? BigDecimal.ZERO : totals.amount());
    }

    @Transactional
    public SupplierReceipt addSupplierReceipt(int companyId, SupplierReceiptCreateRequest request) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        if (request.getRemainingAmount() != null) {
            log.info("Ignoring client-supplied remainingAmount for company {} branch {} supplier {}; server computes it",
                    companyId, request.getBranchId(), request.getSupplierId());
        }

        String key = request.getIdempotencyKey();
        if (key != null && !key.isBlank()) {
            if (key.trim().length() > 256) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PAYMENT_KEY_TOO_LONG", "Payment key exceeds 256 characters");
            }
            if (!supplierReceiptRepository.claimPayment(companyId, request.getBranchId(), request.getSupplierId(), key.trim())) {
                throw new ApiException(HttpStatus.CONFLICT, "SUPPLIER_PAYMENT_DUPLICATE",
                        "Payment already recorded. Refresh the supplier statement before paying again.");
            }
        }

        BigDecimal beforeRemaining = apOpenItemService.purchaseRemaining(
                companyId, request.getBranchId(), request.getSupplierId(), request.getTransId());
        BigDecimal serverRemaining = beforeRemaining.subtract(request.getAmountPaid()).max(BigDecimal.ZERO);

        Timestamp receiptTime = new Timestamp(System.currentTimeMillis());
        SupplierReceipt supplierReceipt = new SupplierReceipt(
                0,
                request.getTransId(),
                request.getAmountPaid(),
                serverRemaining,
                receiptTime,
                request.getUserRecived().trim(),
                request.getSupplierId(),
                request.getType().trim(),
                request.getBranchId()
        );

        SupplierReceipt created = supplierReceiptRepository.createSupplierReceipt(companyId, supplierReceipt);
        if (created == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "SUPPLIER_RECEIPT_INSERT_FAILED", "the ReceiptUser not added -> error in server!");
        }


        String currency = request.getCurrencyCode() == null || request.getCurrencyCode().isBlank()
                ? apOpenItemService.companyCurrency(companyId)
                : request.getCurrencyCode().trim().toUpperCase();
        apOpenItemService.allocateReceipt(
                companyId, request.getBranchId(), request.getSupplierId(), created.getSrId(),
                new OpenItemsWriteModels.AllocationCommand(currency, request.getIdempotencyKey(), request.getAllocations()),
                request.getUserRecived().trim());
        enrichFinanceSupplierReceipt(companyId, created);

        log.info(
                "Recorded supplier receipt for company {} branch {} supplier {} transaction {}",
                companyId,
                request.getBranchId(),
                request.getSupplierId(),
                request.getTransId()
        );
        return created;
    }

    private void enrichFinanceSupplierReceipt(int companyId, SupplierReceipt receipt) {
        if (receipt == null || receipt.getAmountPaid() == null || receipt.getAmountPaid().signum() <= 0) {
            return;
        }

        try {
            FinancePostingRequestItem postingRequest = financeOperationalPostingService.enqueueSupplierPayment(companyId, receipt);
            if (postingRequest != null) {
                receipt.setPostingStatus(postingRequest.getStatus());
                receipt.setPostingRequestId(postingRequest.getPostingRequestId());
                receipt.setJournalId(postingRequest.getJournalEntryId());
                receipt.setPostingFailureReason(postingRequest.getLastError());
            }
        } catch (RuntimeException exception) {
            receipt.setPostingStatus("failed");
            receipt.setPostingFailureReason(exception.getMessage());
            log.warn(
                    "Supplier receipt {} saved for company {} branch {}, but finance posting request was not enqueued: {}",
                    receipt.getSrId(),
                    companyId,
                    receipt.getBranchId(),
                    exception.getMessage()
            );
        }
    }
}
