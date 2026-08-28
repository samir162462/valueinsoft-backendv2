package com.example.valueinsoftbackend.Service.finance;

import com.example.valueinsoftbackend.DatabaseRequests.DbFinanceSetup;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.Model.InventoryTransaction;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.DamagedItem;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.SupplierBProduct;
import com.example.valueinsoftbackend.Model.Sales.ClientReceipt;
import com.example.valueinsoftbackend.Model.Sales.SupplierReceipt;
import com.example.valueinsoftbackend.Model.Request.Finance.FinancePostingRequestCreateRequest;
import com.example.valueinsoftbackend.Model.Finance.FinancePostingRequestItem;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class FinanceOperationalPostingService {

    private static final String DEFAULT_CURRENCY_CODE = "EGP";

    private final DbFinanceSetup dbFinanceSetup;
    private final FinancePostingRequestService financePostingRequestService;
    private final com.example.valueinsoftbackend.DatabaseRequests.DbFinancePostingRequest dbFinancePostingRequest;

    public FinanceOperationalPostingService(DbFinanceSetup dbFinanceSetup,
                                            FinancePostingRequestService financePostingRequestService,
                                            com.example.valueinsoftbackend.DatabaseRequests.DbFinancePostingRequest dbFinancePostingRequest) {
        this.dbFinanceSetup = dbFinanceSetup;
        this.financePostingRequestService = financePostingRequestService;
        this.dbFinancePostingRequest = dbFinancePostingRequest;
    }

    /**
     * Stage 4.2/4.7 (open items): enqueue the GL reversal for a subledger document
     * (client/supplier receipt, credit/debit note) whose issuance posted through the
     * posting-request pipeline.
     *
     * <p>Resolution rules (financial safety):
     * <ul>
     *   <li>No posting request for the original document -> returns {@code null}. Nothing
     *       ever hit the GL (e.g. receipts predating the finance module), so a subledger-only
     *       reversal is correct and complete.</li>
     *   <li>Original request exists but is not {@code posted} with a journal -> CONFLICT.
     *       A pending or failed request could still post later; reversing the subledger now
     *       would let the GL diverge. Ops must resolve the request state first.</li>
     *   <li>Original posted -> a {@code payment/subledger_reversal} request is created whose
     *       adapter mirrors the original journal exactly and flips it to {@code reversed}.
     *       {@code reversalSourceId} must be deterministic per document so the pipeline's
     *       source dedupe makes the reversal idempotent.</li>
     * </ul></p>
     */
    public FinancePostingRequestItem enqueueSubledgerGlReversal(int companyId,
                                                                int branchId,
                                                                String originalSourceModule,
                                                                String originalSourceType,
                                                                String originalSourceId,
                                                                String reversalSourceId,
                                                                String reason,
                                                                String actorName) {
        FinancePostingRequestItem original = dbFinancePostingRequest.findPostingRequestBySource(
                companyId, originalSourceModule, originalSourceType, originalSourceId);
        if (original == null) {
            return null;
        }
        if (original.getJournalEntryId() == null || !"posted".equalsIgnoreCase(original.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "FINANCE_REVERSAL_SOURCE_NOT_POSTED",
                    "The original document's posting request is " + original.getStatus()
                            + "; resolve it before reversing (it could still post after the reversal)");
        }

        LocalDate postingDate = LocalDate.now();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(HttpStatus.CONFLICT, "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open fiscal period exists for the reversal posting date");
        }

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("originalJournalEntryId", original.getJournalEntryId().toString());
        payload.put("originalSourceModule", originalSourceModule);
        payload.put("originalSourceType", originalSourceType);
        payload.put("originalSourceId", originalSourceId);
        payload.put("reason", reason == null || reason.isBlank() ? "Subledger document reversed" : reason.trim());

        return financePostingRequestService.createPostingRequestFromSystem(actorName,
                new FinancePostingRequestCreateRequest(companyId, branchId, "payment", "subledger_reversal",
                        reversalSourceId, postingDate, fiscalPeriodId, payload));
    }

    public void enqueuePosSale(int companyId,
                               Order order,
                               int orderId,
                               Timestamp orderTime,
                               List<DbPosOrder.OrderFinanceCostLine> costLines) {
        enqueuePosSaleAndReturnRequest(companyId, order, orderId, orderTime, costLines);
    }

    public FinancePostingRequestItem enqueuePosSaleAndReturnRequest(int companyId,
                                                                    Order order,
                                                                    int orderId,
                                                                    Timestamp orderTime,
                                                                    List<DbPosOrder.OrderFinanceCostLine> costLines) {
        LocalDate postingDate = orderTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for POS posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                order.getBranchId(),
                "pos",
                "sale",
                "order-" + orderId,
                postingDate,
                fiscalPeriodId,
                buildPosSalePayload(order, orderId, costLines));

        return financePostingRequestService.createPostingRequestFromSystem(order.getSalesUser(), request);
    }

    public void enqueuePosSaleReturn(int companyId,
                                     int branchId,
                                     DbPosOrder.OrderBounceBackContext context,
                                     int refundAmount,
                                     boolean returnedToStock,
                                     Long inventoryMovementId,
                                     Long cashMovementId,
                                     Timestamp returnTime) {
        if (context == null || refundAmount <= 0) {
            return;
        }

        LocalDate postingDate = returnTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for POS return posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "pos",
                "sale_return",
                "order-detail-" + context.getOrderDetailId(),
                postingDate,
                fiscalPeriodId,
                buildPosSaleReturnPayload(context, refundAmount, returnedToStock, inventoryMovementId, cashMovementId));

        financePostingRequestService.createPostingRequestFromSystem(context.getSalesUser(), request);
    }

    public FinancePostingRequestItem enqueuePurchaseInventoryTransaction(int companyId,
                                                    int branchId,
                                                    InventoryTransaction transaction,
                                                    int inventoryTransactionId,
                                                    Long inventoryMovementId) {
        if (transaction.getTransTotal() <= 0 || transaction.getNumItems() <= 0) {
            return null;
        }

        LocalDate postingDate = transaction.getTime().toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for purchase posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "purchase",
                "purchase_invoice",
                "inventory-transaction-" + inventoryTransactionId,
                postingDate,
                fiscalPeriodId,
                buildPurchasePayload(transaction, inventoryTransactionId, inventoryMovementId));

        return financePostingRequestService.createPostingRequestFromSystem(transaction.getUserName(), request);
    }

    public void enqueuePurchaseReturnInventoryTransaction(int companyId,
                                                          int branchId,
                                                          InventoryTransaction transaction,
                                                          int inventoryTransactionId,
                                                          Long inventoryMovementId) {
        if (transaction.getTransTotal() == 0 || transaction.getNumItems() >= 0) {
            return;
        }

        LocalDate postingDate = transaction.getTime().toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for purchase return posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "purchase",
                "purchase_return",
                "inventory-transaction-" + inventoryTransactionId,
                postingDate,
                fiscalPeriodId,
                buildPurchaseReturnPayload(transaction, inventoryTransactionId, inventoryMovementId));

        financePostingRequestService.createPostingRequestFromSystem(transaction.getUserName(), request);
    }

    public FinancePostingRequestItem enqueueSupplierReturn(int companyId,
                                                           int branchId,
                                                           SupplierBProduct returnedProduct) {
        if (returnedProduct == null || returnedProduct.getQuantity() <= 0 || returnedProduct.getCost() <= 0) {
            return null;
        }

        LocalDate postingDate = returnedProduct.getTime().toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for supplier return posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "purchase",
                "supplier_return",
                "supplier-return-" + returnedProduct.getsBPId(),
                postingDate,
                fiscalPeriodId,
                buildSupplierReturnPayload(returnedProduct));

        return financePostingRequestService.createPostingRequestFromSystem(returnedProduct.getUserName(), request);
    }

    public void enqueueInventoryAdjustmentTransaction(int companyId,
                                                      int branchId,
                                                      InventoryTransaction transaction,
                                                      int inventoryTransactionId,
                                                      Long inventoryMovementId) {
        if (transaction.getTransTotal() == 0 || transaction.getNumItems() == 0) {
            return;
        }

        LocalDate postingDate = transaction.getTime().toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for inventory adjustment posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "inventory",
                "inventory_adjustment",
                "inventory-transaction-" + inventoryTransactionId,
                postingDate,
                fiscalPeriodId,
                buildInventoryAdjustmentPayload(transaction, inventoryTransactionId, inventoryMovementId));

        financePostingRequestService.createPostingRequestFromSystem(transaction.getUserName(), request);
    }

    public FinancePostingRequestItem enqueueInventoryAdjustmentCommand(int companyId,
                                                                       int branchId,
                                                                       String actorName,
                                                                       String operationId,
                                                                       long productId,
                                                                       int quantityDelta,
                                                                       BigDecimal adjustmentAmount,
                                                                       Long inventoryMovementId,
                                                                       String reasonCode,
                                                                       String reason,
                                                                       LocalDate postingDate) {
        if (quantityDelta == 0 || adjustmentAmount == null || adjustmentAmount.signum() <= 0) {
            return null;
        }
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for inventory adjustment posting date"
            );
        }

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("operationId", operationId);
        payload.put("direction", quantityDelta > 0 ? "increase" : "decrease");
        payload.put("quantityDelta", quantityDelta);
        payload.put("adjustmentAmount", money(adjustmentAmount));
        payload.put("reasonCode", reasonCode);
        payload.put("reason", reason);
        payload.put("inventoryMovementId", inventoryMovementId);
        payload.put("items", buildInventoryAdjustmentItemPayload(
                productId,
                quantityDelta,
                money(adjustmentAmount),
                inventoryMovementId));

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "inventory",
                "inventory_adjustment",
                "inventory-adjustment-" + operationId,
                postingDate,
                fiscalPeriodId,
                payload
        );
        return financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    public void enqueueDamagedItem(int companyId,
                                   int branchId,
                                   DamagedItem damagedItem,
                                   int damagedItemId,
                                   Long inventoryMovementId) {
        if (damagedItem.getAmountTP() <= 0 || damagedItem.getQuantity() <= 0) {
            return;
        }

        LocalDate postingDate = damagedItem.getTime().toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for damaged inventory posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "inventory",
                "damage",
                "damaged-item-" + damagedItemId,
                postingDate,
                fiscalPeriodId,
                buildDamagedItemPayload(damagedItem, damagedItemId, inventoryMovementId));

        financePostingRequestService.createPostingRequestFromSystem(damagedItem.getCashierUser(), request);
    }

    public FinancePostingRequestItem enqueueInventoryDamageCommand(int companyId,
                                                                    int branchId,
                                                                    String actorName,
                                                                    long damagedItemId,
                                                                    long productId,
                                                                    int quantity,
                                                                    BigDecimal inventoryValue,
                                                                    long inventoryMovementId,
                                                                    String reason,
                                                                    LocalDate postingDate) {
        if (quantity <= 0 || inventoryValue == null || inventoryValue.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for damaged inventory posting date");
        }

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("damagedItemId", damagedItemId);
        payload.put("direction", "decrease");
        payload.put("quantityDelta", -quantity);
        payload.put("adjustmentAmount", money(inventoryValue));
        payload.put("reasonCode", "damage");
        payload.put("reason", reason);
        payload.put("inventoryMovementId", inventoryMovementId);
        payload.put("items", buildInventoryAdjustmentItemPayload(
                productId, -quantity, money(inventoryValue), inventoryMovementId));

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "inventory",
                "damage",
                "damaged-item-" + damagedItemId,
                postingDate,
                fiscalPeriodId,
                payload);
        return financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    public void enqueueDamagedItemSettlement(int companyId,
                                            int branchId,
                                            DamagedItem damagedItem,
                                            int damagedItemId) {
        if (damagedItem.getAmountTP() <= 0) {
            return;
        }

        LocalDate postingDate = LocalDate.now();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            return; // Or handle as error
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "payment",
                "damage_settlement",
                "damaged-item-settlement-" + damagedItemId,
                postingDate,
                fiscalPeriodId,
                Map.of(
                        "amount", money(damagedItem.getAmountTP()),
                        "damagedItemId", damagedItemId,
                        "productName", damagedItem.getProductName(),
                        "settledBy", damagedItem.getCashierUser()
                ));

        financePostingRequestService.createPostingRequestFromSystem(damagedItem.getCashierUser(), request);
    }

    public void enqueueBranchStockTransfer(int companyId,
                                           int sourceBranchId,
                                           int destinationBranchId,
                                           String transferSourceId,
                                           int productId,
                                           int quantity,
                                           BigDecimal transferAmount,
                                           Long sourceInventoryMovementId,
                                           Long destinationInventoryMovementId,
                                           Timestamp transferTime,
                                           String actorName) {
        if (transferAmount == null || transferAmount.compareTo(BigDecimal.ZERO) <= 0 || quantity <= 0) {
            return;
        }
        if (sourceBranchId <= 0 || destinationBranchId <= 0 || sourceBranchId == destinationBranchId) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "FINANCE_STOCK_TRANSFER_BRANCH_INVALID",
                    "Branch stock transfer requires different positive source and destination branches");
        }

        LocalDate postingDate = transferTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for stock transfer posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                null,
                "inventory",
                "stock_transfer",
                transferSourceId,
                postingDate,
                fiscalPeriodId,
                buildBranchStockTransferPayload(
                        sourceBranchId,
                        destinationBranchId,
                        productId,
                        quantity,
                        transferAmount,
                        sourceInventoryMovementId,
                        destinationInventoryMovementId));

        financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    public void enqueueCashSafeDrop(int companyId,
                                    int branchId,
                                    int shiftId,
                                    Long cashMovementId,
                                    BigDecimal amount,
                                    Timestamp movementTime,
                                    String actorName) {
        enqueuePaymentSettlement(
                companyId,
                branchId,
                "safe_drop",
                "cash-movement-" + cashMovementId,
                amount,
                "cash",
                "safe",
                "cash-movement-" + cashMovementId,
                movementTime,
                actorName,
                Map.of("shiftId", shiftId, "cashMovementId", cashMovementId));
    }

    public void enqueueCashDrawerClose(int companyId,
                                       int branchId,
                                       int shiftId,
                                       Long cashMovementId,
                                       BigDecimal amount,
                                       Timestamp movementTime,
                                       String actorName) {
        enqueuePaymentSettlement(
                companyId,
                branchId,
                "cash_drawer_close",
                "shift-close-" + shiftId,
                amount,
                "cash",
                "safe",
                "shift-close-" + shiftId,
                movementTime,
                actorName,
                Map.of("shiftId", shiftId, "cashMovementId", cashMovementId));
    }

    public void enqueueImportedProviderSettlement(int companyId,
                                                  Integer branchId,
                                                  String sourceType,
                                                  String sourceId,
                                                  BigDecimal grossAmount,
                                                  BigDecimal feeAmount,
                                                  BigDecimal netAmount,
                                                  String settlementMethod,
                                                  String destination,
                                                  String paymentId,
                                                  Timestamp settlementTime,
                                                  String actorName,
                                                  Map<String, Object> extraPayload) {
        if (grossAmount == null || grossAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        LocalDate postingDate = settlementTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for provider settlement posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "payment",
                sourceType,
                sourceId,
                postingDate,
                fiscalPeriodId,
                buildImportedProviderSettlementPayload(
                        grossAmount,
                        feeAmount,
                        netAmount,
                        settlementMethod,
                        destination,
                        paymentId,
                        extraPayload));

        financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    public void enqueueBillingBalanceSettlement(int companyId,
                                                Integer branchId,
                                                long billingInvoiceId,
                                                long billingPaymentId,
                                                long billingPaymentAllocationId,
                                                BigDecimal amount,
                                                String currencyCode,
                                                Timestamp settlementTime,
                                                String actorName) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        LocalDate postingDate = settlementTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for billing balance settlement posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "payment",
                "billing_balance_settlement",
                "billing-payment-" + billingPaymentId,
                postingDate,
                fiscalPeriodId,
                buildBillingBalanceSettlementPayload(
                        billingInvoiceId,
                        billingPaymentId,
                        billingPaymentAllocationId,
                        amount,
                        currencyCode));

        financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    public void enqueueBillingBalanceCredit(int companyId,
                                            long billingAccountId,
                                            long billingAccountLedgerId,
                                            BigDecimal amount,
                                            String currencyCode,
                                            String fundingSource,
                                            String creditReason,
                                            String reference,
                                            Timestamp creditTime,
                                            String actorName) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        LocalDate postingDate = creditTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            fiscalPeriodId = dbFinanceSetup.ensureStandardPostingFiscalPeriodForDate(
                    companyId,
                    postingDate,
                    currencyCode
            );
        }
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for billing balance credit posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                null,
                "payment",
                "billing_balance_credit",
                "billing-ledger-" + billingAccountLedgerId,
                postingDate,
                fiscalPeriodId,
                buildBillingBalanceCreditPayload(
                        billingAccountId,
                        billingAccountLedgerId,
                        amount,
                        currencyCode,
                        fundingSource,
                        creditReason,
                        reference));

        financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    public void enqueueBillingPaymentReversal(int companyId,
                                              Integer branchId,
                                              long billingInvoiceId,
                                              long reversalBillingPaymentId,
                                              long reversalBillingPaymentAllocationId,
                                              long originalBillingPaymentId,
                                              long originalBillingPaymentAllocationId,
                                              BigDecimal amount,
                                              String currencyCode,
                                              String reversalPaymentSource,
                                              String originalPaymentSource,
                                              String providerCode,
                                              String reference,
                                              Timestamp reversalTime,
                                              String actorName) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        LocalDate postingDate = reversalTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for billing payment reversal posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "payment",
                "billing_payment_reversal",
                "billing-reversal-payment-" + reversalBillingPaymentId,
                postingDate,
                fiscalPeriodId,
                buildBillingPaymentReversalPayload(
                        billingInvoiceId,
                        reversalBillingPaymentId,
                        reversalBillingPaymentAllocationId,
                        originalBillingPaymentId,
                        originalBillingPaymentAllocationId,
                        amount,
                        currencyCode,
                        reversalPaymentSource,
                        originalPaymentSource,
                        providerCode,
                        reference));

        financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    public void enqueueClientReceipt(int companyId, ClientReceipt receipt) {
        if (receipt == null || receipt.getAmount() == null || receipt.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        Timestamp receiptTime = receipt.getTime() == null ? new Timestamp(System.currentTimeMillis()) : receipt.getTime();
        LocalDate postingDate = receiptTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for customer receipt posting date");
        }

        boolean payout = receipt.getType() != null
                && receipt.getType().replaceAll("[^A-Za-z0-9]", "").equalsIgnoreCase("ClientPayout");
        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                receipt.getBranchId(),
                "payment",
                payout ? "customer_payout" : "customer_receipt",
                "client-receipt-" + receipt.getCrId(),
                postingDate,
                fiscalPeriodId,
                buildClientReceiptPayload(receipt));

        financePostingRequestService.createPostingRequestFromSystem(receipt.getUserName(), request);
    }

    public FinancePostingRequestItem enqueueArCreditNote(int companyId, int branchId, int clientId,
                                                          long noteId, BigDecimal amount, String currencyCode,
                                                          String actorName) {
        LocalDate postingDate = LocalDate.now();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(HttpStatus.CONFLICT, "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open fiscal period exists for credit-note posting date");
        }
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", currencyCode);
        payload.put("customerId", clientId);
        payload.put("refundAmount", money(amount));
        payload.put("salesReturnAmount", money(amount));
        payload.put("taxAmount", money(0));
        payload.put("refundMethod", "receivable");
        payload.put("returnedToStock", false);
        payload.put("items", List.of());
        return financePostingRequestService.createPostingRequestFromSystem(actorName,
                new FinancePostingRequestCreateRequest(companyId, branchId, "pos", "sale_return",
                        "ar-credit-note-" + noteId, postingDate, fiscalPeriodId, payload));
    }

    public FinancePostingRequestItem enqueueApDebitNote(int companyId, int branchId, int supplierId,
                                                         long noteId, BigDecimal amount, String currencyCode,
                                                         String actorName) {
        LocalDate postingDate = LocalDate.now();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(HttpStatus.CONFLICT, "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open fiscal period exists for debit-note posting date");
        }
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", currencyCode);
        payload.put("supplierId", supplierId);
        payload.put("inventoryAmount", money(amount));
        payload.put("returnAmount", money(amount));
        payload.put("paidAmount", money(0));
        payload.put("remainingAmount", money(amount));
        payload.put("paymentMethod", "cash");
        payload.put("items", List.of());
        return financePostingRequestService.createPostingRequestFromSystem(actorName,
                new FinancePostingRequestCreateRequest(companyId, branchId, "purchase", "purchase_return",
                        "ap-debit-note-" + noteId, postingDate, fiscalPeriodId, payload));
    }

    public com.example.valueinsoftbackend.Model.Finance.FinancePostingRequestItem enqueueSupplierPayment(int companyId, SupplierReceipt receipt) {
        if (receipt == null || receipt.getAmountPaid() == null || receipt.getAmountPaid().compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }

        Timestamp receiptTime = receipt.getReceiptTime() == null ? new Timestamp(System.currentTimeMillis()) : receipt.getReceiptTime();
        LocalDate postingDate = receiptTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for supplier payment posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                receipt.getBranchId(),
                "payment",
                "supplier_payment",
                "supplier-receipt-" + receipt.getSrId(),
                postingDate,
                fiscalPeriodId,
                buildSupplierPaymentPayload(receipt));

        return financePostingRequestService.createPostingRequestFromSystem(receipt.getUserRecived(), request);
    }

    /**
     * Client trade-in receipt (shop buys inventory from an existing client).
     * Posted by the purchase adapter as:
     *   Debit  purchase.inventory        (full received value)
     *   Credit purchase.<paymentMethod>  (paid amount, when any)
     *   Credit purchase.client_payable   (remaining amount, customer dimension)
     */
    public FinancePostingRequestItem enqueueClientTradeInReceipt(int companyId,
                                                                 int branchId,
                                                                 int clientId,
                                                                 long tradeInReceiptId,
                                                                 long productId,
                                                                 long inventoryMovementId,
                                                                 int quantity,
                                                                 BigDecimal totalAmount,
                                                                 BigDecimal paidAmount,
                                                                 String paymentMethod,
                                                                 Timestamp receiptTime,
                                                                 String actorName) {
        if (totalAmount == null || totalAmount.compareTo(BigDecimal.ZERO) <= 0 || quantity <= 0) {
            return null;
        }

        LocalDate postingDate = receiptTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for client trade-in posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "purchase",
                "client_tradein_receipt",
                "client-tradein-" + tradeInReceiptId,
                postingDate,
                fiscalPeriodId,
                buildClientTradeInReceiptPayload(clientId, tradeInReceiptId, productId, inventoryMovementId,
                        quantity, totalAmount, paidAmount, paymentMethod));

        return financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    /**
     * Payment made to a client to settle an outstanding trade-in payable.
     * Posted by the payment adapter as:
     *   Debit  purchase.client_payable   (customer dimension)
     *   Credit payment.<method>
     */
    public FinancePostingRequestItem enqueueClientTradeInPayment(int companyId,
                                                                 int branchId,
                                                                 int clientId,
                                                                 long paymentId,
                                                                 BigDecimal amount,
                                                                 String paymentMethod,
                                                                 Timestamp paymentTime,
                                                                 String actorName) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }

        Timestamp effectiveTime = paymentTime == null ? new Timestamp(System.currentTimeMillis()) : paymentTime;
        LocalDate postingDate = effectiveTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for client trade-in payment posting date");
        }

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("clientId", clientId);
        payload.put("amountPaid", money(amount));
        payload.put("paymentMethod", paymentMethod == null || paymentMethod.isBlank() ? "cash" : paymentMethod.trim());
        payload.put("paymentId", "client-tradein-payment-" + paymentId);
        payload.put("clientTradeInPaymentId", paymentId);

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "payment",
                "client_tradein_payment",
                "client-tradein-payment-" + paymentId,
                postingDate,
                fiscalPeriodId,
                payload);

        return financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    private Map<String, Object> buildClientTradeInReceiptPayload(int clientId,
                                                                 long tradeInReceiptId,
                                                                 long productId,
                                                                 long inventoryMovementId,
                                                                 int quantity,
                                                                 BigDecimal totalAmount,
                                                                 BigDecimal paidAmount,
                                                                 String paymentMethod) {
        BigDecimal safePaid = paidAmount == null ? BigDecimal.ZERO.setScale(4) : money(paidAmount);
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("clientId", clientId);
        payload.put("clientTradeInReceiptId", tradeInReceiptId);
        payload.put("productId", productId);
        payload.put("quantity", quantity);
        payload.put("inventoryAmount", money(totalAmount));
        payload.put("taxAmount", money(0));
        payload.put("grossAmount", money(totalAmount));
        payload.put("paidAmount", safePaid);
        payload.put("paymentMethod", paymentMethod);
        payload.put("paymentId", safePaid.compareTo(BigDecimal.ZERO) > 0 ? "client-tradein-" + tradeInReceiptId : null);
        payload.put("inventoryMovementId", inventoryMovementId);
        return payload;
    }

    public void enqueueExpense(int companyId,
                               int branchId,
                               com.example.valueinsoftbackend.Model.Expenses expense,
                               String actorName) {
        if (expense == null || expense.getAmount() == null || expense.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        LocalDate postingDate = expense.getTime().toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for expense posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "expense",
                "operational_expense",
                "expense-" + expense.getEId(),
                postingDate,
                fiscalPeriodId,
                Map.of(
                        "amount", money(expense.getAmount()),
                        "expenseAccountId", expense.getExpenseAccountId(),
                        "paymentAccountId", expense.getPaymentAccountId(),
                        "description", expense.getName(),
                        "userName", expense.getUser(),
                        "type", expense.getType()
                ));

        financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    private void enqueuePaymentSettlement(int companyId,
                                          int branchId,
                                          String sourceType,
                                          String sourceId,
                                          BigDecimal amount,
                                          String settlementMethod,
                                          String destination,
                                          String paymentId,
                                          Timestamp movementTime,
                                          String actorName,
                                          Map<String, Object> extraPayload) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        LocalDate postingDate = movementTime.toLocalDateTime().toLocalDate();
        UUID fiscalPeriodId = dbFinanceSetup.findPostingFiscalPeriodIdForDate(companyId, postingDate);
        if (fiscalPeriodId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FINANCE_POSTING_PERIOD_NOT_FOUND",
                    "No open or soft-locked finance fiscal period exists for payment settlement posting date");
        }

        FinancePostingRequestCreateRequest request = new FinancePostingRequestCreateRequest(
                companyId,
                branchId,
                "payment",
                sourceType,
                sourceId,
                postingDate,
                fiscalPeriodId,
                buildPaymentSettlementPayload(amount, settlementMethod, destination, paymentId, extraPayload));

        financePostingRequestService.createPostingRequestFromSystem(actorName, request);
    }

    private Map<String, Object> buildPosSalePayload(Order order,
                                                    int orderId,
                                                    List<DbPosOrder.OrderFinanceCostLine> costLines) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("orderId", orderId);
        payload.put("customerId", positiveOrNull(order.getClientId()));
        payload.put("netAmount", money(order.getOrderTotal()));
        payload.put("discountAmount", money(order.getOrderDiscount()));
        payload.put("taxAmount", money(0));
        payload.put("paymentMethod", order.getOrderType());
        payload.put("salesUser", order.getSalesUser());
        payload.put("items", buildItemPayload(costLines));
        return payload;
    }

    private Map<String, Object> buildPosSaleReturnPayload(DbPosOrder.OrderBounceBackContext context,
                                                          int refundAmount,
                                                          boolean returnedToStock,
                                                          Long inventoryMovementId,
                                                          Long cashMovementId) {
        BigDecimal returnedCost = money(context.getInventoryCost());

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("originalOrderId", context.getOrderId());
        payload.put("orderDetailId", context.getOrderDetailId());
        payload.put("customerId", context.getClientId());
        payload.put("refundAmount", money(refundAmount));
        payload.put("salesReturnAmount", money(refundAmount));
        payload.put("taxAmount", money(0));
        String returnMethod = context.getOrderType() == null || context.getOrderType().isBlank()
                ? "cash"
                : PaymentTypeClassifier.classify(context.getOrderType()).mappingKey();
        payload.put("refundMethod", returnMethod);
        payload.put("returnedToStock", returnedToStock);
        payload.put("paymentId", cashMovementId == null ? null : "cash-movement-" + cashMovementId);
        payload.put("inventoryMovementId", inventoryMovementId);
        payload.put("items", buildReturnItemPayload(context, returnedCost, inventoryMovementId));
        return payload;
    }

    private List<Map<String, Object>> buildReturnItemPayload(DbPosOrder.OrderBounceBackContext context,
                                                             BigDecimal returnedCost,
                                                             Long inventoryMovementId) {
        if (context.getProductId() <= 0 || context.getQuantity() <= 0 || returnedCost.compareTo(BigDecimal.ZERO) <= 0) {
            return List.of();
        }

        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("productId", context.getProductId());
        item.put("quantity", context.getQuantity());
        item.put("unitCost", returnedCost.divide(
                BigDecimal.valueOf(context.getQuantity()),
                4,
                RoundingMode.HALF_UP));
        item.put("totalCost", returnedCost);
        item.put("inventoryMovementId", inventoryMovementId);
        return List.of(item);
    }

    private Map<String, Object> buildPurchasePayload(InventoryTransaction transaction,
                                                     int inventoryTransactionId,
                                                     Long inventoryMovementId) {
        BigDecimal inventoryAmount = money(transaction.getTransTotal());
        BigDecimal remainingAmount = money(Math.max(transaction.getRemainingAmount(), 0));
        BigDecimal paidAmount = inventoryAmount.subtract(remainingAmount).setScale(4, RoundingMode.HALF_UP);
        if (paidAmount.compareTo(BigDecimal.ZERO) < 0) {
            paidAmount = BigDecimal.ZERO.setScale(4);
        }

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("inventoryTransactionId", inventoryTransactionId);
        payload.put("supplierId", positiveOrNull(transaction.getSupplierId()));
        payload.put("inventoryAmount", inventoryAmount);
        payload.put("taxAmount", money(0));
        payload.put("grossAmount", inventoryAmount);
        payload.put("paidAmount", paidAmount);
        payload.put("paymentMethod", transaction.getPayType());
        payload.put("paymentId", inventoryTransactionId > 0 ? "inventory-transaction-" + inventoryTransactionId : null);
        payload.put("inventoryMovementId", inventoryMovementId);
        payload.put("items", buildPurchaseItemPayload(transaction, inventoryMovementId));
        return payload;
    }

    private Map<String, Object> buildPurchaseReturnPayload(InventoryTransaction transaction,
                                                           int inventoryTransactionId,
                                                           Long inventoryMovementId) {
        BigDecimal returnAmount = money(BigDecimal.valueOf(Math.abs((long) transaction.getTransTotal())));
        BigDecimal outstandingAmount = money(Math.max(transaction.getRemainingAmount(), 0));
        BigDecimal refundedAmount = returnAmount.subtract(outstandingAmount).setScale(4, RoundingMode.HALF_UP);
        if (refundedAmount.compareTo(BigDecimal.ZERO) < 0) {
            refundedAmount = BigDecimal.ZERO.setScale(4);
        }

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("inventoryTransactionId", inventoryTransactionId);
        payload.put("supplierId", positiveOrNull(transaction.getSupplierId()));
        payload.put("inventoryAmount", returnAmount);
        payload.put("returnAmount", returnAmount);
        payload.put("taxAmount", money(0));
        payload.put("grossAmount", returnAmount);
        payload.put("refundedAmount", refundedAmount);
        payload.put("paymentMethod", transaction.getPayType());
        payload.put("paymentId", refundedAmount.compareTo(BigDecimal.ZERO) > 0
                ? "inventory-transaction-" + inventoryTransactionId
                : null);
        payload.put("inventoryMovementId", inventoryMovementId);
        payload.put("returnReason", transaction.getTransactionType());
        payload.put("items", buildPurchaseReturnItemPayload(transaction, inventoryMovementId));
        return payload;
    }

    private List<Map<String, Object>> buildPurchaseItemPayload(InventoryTransaction transaction,
                                                               Long inventoryMovementId) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("productId", transaction.getProductId());
        item.put("quantity", transaction.getNumItems());
        item.put("totalCost", money(transaction.getTransTotal()));
        item.put("inventoryMovementId", inventoryMovementId);
        return List.of(item);
    }

    private List<Map<String, Object>> buildPurchaseReturnItemPayload(InventoryTransaction transaction,
                                                                     Long inventoryMovementId) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("productId", transaction.getProductId());
        item.put("quantity", Math.abs(transaction.getNumItems()));
        item.put("totalCost", money(BigDecimal.valueOf(Math.abs((long) transaction.getTransTotal()))));
        item.put("inventoryMovementId", inventoryMovementId);
        return List.of(item);
    }

    private Map<String, Object> buildSupplierReturnPayload(SupplierBProduct returnedProduct) {
        BigDecimal returnAmount = money(BigDecimal.valueOf((long) returnedProduct.getQuantity() * returnedProduct.getCost()));
        BigDecimal requestedRefund = money(Math.max(returnedProduct.getsPaid(), 0));
        BigDecimal refundedAmount = requestedRefund.min(returnAmount).setScale(4, RoundingMode.HALF_UP);

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("supplierReturnId", returnedProduct.getsBPId());
        payload.put("orderDetailsId", returnedProduct.getOrderDetailsId());
        payload.put("supplierId", positiveOrNull(returnedProduct.getSupplierId()));
        payload.put("inventoryAmount", returnAmount);
        payload.put("returnAmount", returnAmount);
        payload.put("taxAmount", money(0));
        payload.put("grossAmount", returnAmount);
        payload.put("refundedAmount", refundedAmount);
        payload.put("paymentMethod", refundedAmount.compareTo(BigDecimal.ZERO) > 0 ? "cash" : null);
        payload.put("paymentId", refundedAmount.compareTo(BigDecimal.ZERO) > 0
                ? "supplier-return-" + returnedProduct.getsBPId()
                : null);
        payload.put("returnReason", returnedProduct.getDesc());
        payload.put("items", buildSupplierReturnItemPayload(returnedProduct, returnAmount));
        return payload;
    }

    private List<Map<String, Object>> buildSupplierReturnItemPayload(SupplierBProduct returnedProduct,
                                                                     BigDecimal returnAmount) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("productId", returnedProduct.getProductId());
        item.put("quantity", returnedProduct.getQuantity());
        item.put("totalCost", returnAmount);
        item.put("supplierReturnId", returnedProduct.getsBPId());
        return List.of(item);
    }

    private Map<String, Object> buildInventoryAdjustmentPayload(InventoryTransaction transaction,
                                                               int inventoryTransactionId,
                                                               Long inventoryMovementId) {
        String direction = transaction.getNumItems() > 0 ? "increase" : "decrease";
        BigDecimal adjustmentAmount = money(BigDecimal.valueOf(Math.abs((long) transaction.getTransTotal())));

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("inventoryTransactionId", inventoryTransactionId);
        payload.put("direction", direction);
        payload.put("quantityDelta", transaction.getNumItems());
        payload.put("adjustmentAmount", adjustmentAmount);
        payload.put("reasonCode", "manual_inventory_transaction");
        payload.put("reason", transaction.getTransactionType());
        payload.put("inventoryMovementId", inventoryMovementId);
        payload.put("items", buildInventoryAdjustmentItemPayload(
                transaction.getProductId(),
                transaction.getNumItems(),
                adjustmentAmount,
                inventoryMovementId));
        return payload;
    }

    private Map<String, Object> buildDamagedItemPayload(DamagedItem damagedItem,
                                                        int damagedItemId,
                                                        Long inventoryMovementId) {
        BigDecimal adjustmentAmount = money(damagedItem.getAmountTP());

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("damagedItemId", damagedItemId);
        payload.put("direction", "decrease");
        payload.put("quantityDelta", damagedItem.getQuantity() * -1);
        payload.put("adjustmentAmount", adjustmentAmount);
        payload.put("reasonCode", "damage");
        payload.put("reason", damagedItem.getReason());
        payload.put("inventoryMovementId", inventoryMovementId);
        payload.put("items", buildInventoryAdjustmentItemPayload(
                damagedItem.getProductId(),
                damagedItem.getQuantity() * -1,
                adjustmentAmount,
                inventoryMovementId));
        return payload;
    }

    private Map<String, Object> buildBranchStockTransferPayload(int sourceBranchId,
                                                                int destinationBranchId,
                                                                int productId,
                                                                int quantity,
                                                                BigDecimal transferAmount,
                                                                Long sourceInventoryMovementId,
                                                                Long destinationInventoryMovementId) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("sourceBranchId", sourceBranchId);
        payload.put("destinationBranchId", destinationBranchId);
        payload.put("transferAmount", money(transferAmount));
        payload.put("items", buildBranchStockTransferItems(
                sourceBranchId,
                destinationBranchId,
                productId,
                quantity,
                transferAmount,
                sourceInventoryMovementId,
                destinationInventoryMovementId));
        return payload;
    }

    private List<Map<String, Object>> buildBranchStockTransferItems(int sourceBranchId,
                                                                    int destinationBranchId,
                                                                    int productId,
                                                                    int quantity,
                                                                    BigDecimal transferAmount,
                                                                    Long sourceInventoryMovementId,
                                                                    Long destinationInventoryMovementId) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("productId", productId > 0 ? productId : null);
        item.put("sourceBranchId", sourceBranchId);
        item.put("destinationBranchId", destinationBranchId);
        item.put("quantity", quantity);
        item.put("totalCost", money(transferAmount));
        item.put("sourceInventoryMovementId", sourceInventoryMovementId);
        item.put("destinationInventoryMovementId", destinationInventoryMovementId);
        return List.of(item);
    }

    private List<Map<String, Object>> buildInventoryAdjustmentItemPayload(long productId,
                                                                         int quantityDelta,
                                                                         BigDecimal adjustmentAmount,
                                                                         Long inventoryMovementId) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("productId", productId);
        item.put("quantityDelta", quantityDelta);
        item.put("totalCost", adjustmentAmount);
        item.put("inventoryMovementId", inventoryMovementId);
        return List.of(item);
    }

    private Map<String, Object> buildPaymentSettlementPayload(BigDecimal amount,
                                                              String settlementMethod,
                                                              String destination,
                                                              String paymentId,
                                                              Map<String, Object> extraPayload) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("grossAmount", money(amount));
        payload.put("netAmount", money(amount));
        payload.put("feeAmount", money(0));
        payload.put("settlementMethod", settlementMethod);
        payload.put("destination", destination);
        payload.put("paymentId", paymentId);
        if (extraPayload != null) {
            payload.putAll(extraPayload);
        }
        return payload;
    }

    private Map<String, Object> buildImportedProviderSettlementPayload(BigDecimal grossAmount,
                                                                       BigDecimal feeAmount,
                                                                       BigDecimal netAmount,
                                                                       String settlementMethod,
                                                                       String destination,
                                                                       String paymentId,
                                                                       Map<String, Object> extraPayload) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("grossAmount", money(grossAmount));
        payload.put("netAmount", money(netAmount));
        payload.put("feeAmount", money(feeAmount));
        payload.put("settlementMethod", settlementMethod);
        payload.put("destination", destination);
        payload.put("paymentId", paymentId);
        if (extraPayload != null) {
            payload.putAll(extraPayload);
        }
        return payload;
    }

    private Map<String, Object> buildBillingBalanceSettlementPayload(long billingInvoiceId,
                                                                     long billingPaymentId,
                                                                     long billingPaymentAllocationId,
                                                                     BigDecimal amount,
                                                                     String currencyCode) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", currencyCode == null || currencyCode.isBlank() ? DEFAULT_CURRENCY_CODE : currencyCode.trim().toUpperCase());
        payload.put("amount", money(amount));
        payload.put("billingInvoiceId", billingInvoiceId);
        payload.put("billingPaymentId", billingPaymentId);
        payload.put("billingPaymentAllocationId", billingPaymentAllocationId);
        payload.put("paymentId", "billing-payment-" + billingPaymentId);
        payload.put("paymentSource", "COMPANY_BALANCE");
        return payload;
    }

    private Map<String, Object> buildBillingBalanceCreditPayload(long billingAccountId,
                                                                 long billingAccountLedgerId,
                                                                 BigDecimal amount,
                                                                 String currencyCode,
                                                                 String fundingSource,
                                                                 String creditReason,
                                                                 String reference) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", currencyCode == null || currencyCode.isBlank() ? DEFAULT_CURRENCY_CODE : currencyCode.trim().toUpperCase());
        payload.put("amount", money(amount));
        payload.put("billingAccountId", billingAccountId);
        payload.put("billingAccountLedgerId", billingAccountLedgerId);
        payload.put("fundingSource", fundingSource);
        payload.put("creditReason", creditReason);
        payload.put("reference", reference);
        payload.put("paymentId", "billing-ledger-" + billingAccountLedgerId);
        return payload;
    }

    private Map<String, Object> buildBillingPaymentReversalPayload(long billingInvoiceId,
                                                                   long reversalBillingPaymentId,
                                                                   long reversalBillingPaymentAllocationId,
                                                                   long originalBillingPaymentId,
                                                                   long originalBillingPaymentAllocationId,
                                                                   BigDecimal amount,
                                                                   String currencyCode,
                                                                   String reversalPaymentSource,
                                                                   String originalPaymentSource,
                                                                   String providerCode,
                                                                   String reference) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", currencyCode == null || currencyCode.isBlank() ? DEFAULT_CURRENCY_CODE : currencyCode.trim().toUpperCase());
        payload.put("amount", money(amount));
        payload.put("billingInvoiceId", billingInvoiceId);
        payload.put("billingPaymentId", reversalBillingPaymentId);
        payload.put("billingPaymentAllocationId", reversalBillingPaymentAllocationId);
        payload.put("originalBillingPaymentId", originalBillingPaymentId);
        payload.put("originalBillingPaymentAllocationId", originalBillingPaymentAllocationId);
        payload.put("paymentSource", reversalPaymentSource);
        payload.put("originalPaymentSource", originalPaymentSource);
        payload.put("providerCode", providerCode);
        payload.put("reference", reference);
        payload.put("paymentId", "billing-reversal-payment-" + reversalBillingPaymentId);
        return payload;
    }

    private Map<String, Object> buildClientReceiptPayload(ClientReceipt receipt) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("customerId", receipt.getClientId());
        payload.put("amount", money(receipt.getAmount()));
        payload.put("paymentMethod", "cash");
        payload.put("paymentId", "client-receipt-" + receipt.getCrId());
        payload.put("clientReceiptId", receipt.getCrId());
        payload.put("receiptType", receipt.getType());
        return payload;
    }

    private Map<String, Object> buildSupplierPaymentPayload(SupplierReceipt receipt) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("currencyCode", DEFAULT_CURRENCY_CODE);
        payload.put("supplierId", receipt.getSupplierId());
        payload.put("amountPaid", money(receipt.getAmountPaid()));
        payload.put("paymentMethod", "cash");
        payload.put("paymentId", "supplier-receipt-" + receipt.getSrId());
        payload.put("supplierReceiptId", receipt.getSrId());
        payload.put("inventoryTransactionId", receipt.getTransId());
        payload.put("receiptType", receipt.getType());
        return payload;
    }

    private List<Map<String, Object>> buildItemPayload(List<DbPosOrder.OrderFinanceCostLine> costLines) {
        if (costLines == null || costLines.isEmpty()) {
            return List.of();
        }

        ArrayList<Map<String, Object>> items = new ArrayList<>();
        for (DbPosOrder.OrderFinanceCostLine costLine : costLines) {
            if (costLine.productId() <= 0 || costLine.quantity() <= 0 || costLine.totalCost() == null) {
                continue;
            }
            if (costLine.totalCost().compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            LinkedHashMap<String, Object> item = new LinkedHashMap<>();
            item.put("productId", costLine.productId());
            item.put("quantity", costLine.quantity());
            item.put("unitCost", money(costLine.unitCost()));
            item.put("totalCost", money(costLine.totalCost()));
            items.add(item);
        }
        return items;
    }

    private Integer positiveOrNull(int value) {
        return value > 0 ? value : null;
    }

    private BigDecimal money(int value) {
        return money(BigDecimal.valueOf(value));
    }

    private BigDecimal money(BigDecimal value) {
        if (value == null) {
            return BigDecimal.ZERO.setScale(4);
        }
        return value.setScale(4, RoundingMode.HALF_UP);
    }
}
