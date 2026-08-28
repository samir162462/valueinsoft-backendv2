package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.ReceiptReviewItem;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.ReceiptSnapshot;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.BillingBalanceCreditRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingBalanceCreditResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.ProofUrlResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.ReviewItem;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.ReviewPageResponse;
import com.example.valueinsoftbackend.Service.StorageService;
import com.example.valueinsoftbackend.Service.platform.PlatformAuthorizationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class BillingInstaPayReconciliationService {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "REJECTED");

    private final DbBillingTopUpReceipts receipts;
    private final DbBillingWriteModels billingWrites;
    private final BillingBalanceService billingBalanceService;
    private final StorageService storageService;
    private final PlatformAuthorizationService platformAuthorizationService;
    private final ObjectMapper objectMapper;
    private final BillingInstaPayMetrics metrics;

    public BillingInstaPayReconciliationService(DbBillingTopUpReceipts receipts,
                                                DbBillingWriteModels billingWrites,
                                                BillingBalanceService billingBalanceService,
                                                StorageService storageService,
                                                PlatformAuthorizationService platformAuthorizationService,
                                                ObjectMapper objectMapper,
                                                BillingInstaPayMetrics metrics) {
        this.receipts = receipts;
        this.billingWrites = billingWrites;
        this.billingBalanceService = billingBalanceService;
        this.storageService = storageService;
        this.platformAuthorizationService = platformAuthorizationService;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    public ReviewPageResponse findForAuthenticatedUser(String authenticatedName,
                                                       String status,
                                                       Integer companyId,
                                                       int page,
                                                       int size) {
        platformAuthorizationService.requirePlatformCapability(authenticatedName, "platform.billing.read");
        String safeStatus = normalizeStatus(status);
        int safePage = Math.max(1, page);
        int safeSize = size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        DbBillingTopUpReceipts.ReceiptReviewPage result = receipts.findForReview(
                safeStatus,
                companyId,
                safeSize,
                (safePage - 1) * safeSize
        );
        metrics.reviewQueueObserved(safeStatus, result.totalItems());
        int totalPages = result.totalItems() == 0
                ? 0
                : (int) Math.ceil((double) result.totalItems() / safeSize);
        return new ReviewPageResponse(
                result.items().stream().map(this::reviewItem).toList(),
                safePage,
                safeSize,
                result.totalItems(),
                totalPages
        );
    }

    public ProofUrlResponse proofUrlForAuthenticatedUser(String authenticatedName, long receiptId) {
        platformAuthorizationService.requirePlatformCapability(authenticatedName, "platform.billing.read");
        ReceiptSnapshot receipt = requireReceipt(receipts.findById(receiptId));
        return new ProofUrlResponse(receiptId, storageService.generatePresignedDownloadUrl(receipt.fileKey()).toString());
    }

    @Transactional
    public DecisionResponse decideForAuthenticatedUser(String authenticatedName,
                                                       long receiptId,
                                                       DecisionRequest request) {
        platformAuthorizationService.requirePlatformCapability(authenticatedName, "platform.admin.write");
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_DECISION_REQUIRED", "Decision request is required");
        }

        String decision = requiredDecision(request.decision());
        ReceiptSnapshot receipt = requireReceipt(receipts.lockById(receiptId));
        if (!"PENDING".equalsIgnoreCase(receipt.reconciliationStatus())) {
            return replayOrConflict(receipt, request, decision);
        }

        if ("REJECT".equals(decision)) {
            return reject(receipt, authenticatedName, requiredNote(request.note()));
        }
        return approve(receipt, authenticatedName, request);
    }

    private DecisionResponse approve(ReceiptSnapshot receipt,
                                     String actorName,
                                     DecisionRequest request) {
        BigDecimal confirmedAmount = money(request.confirmedAmount(), "BILLING_INSTAPAY_CONFIRMED_AMOUNT_REQUIRED");
        if (confirmedAmount.compareTo(receipt.expectedAmount()) != 0) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_CONFIRMED_AMOUNT_MISMATCH",
                    "Confirmed bank amount must exactly match the requested top-up amount");
        }
        String bankReference = requiredText(request.bankReference(), 128,
                "BILLING_INSTAPAY_BANK_REFERENCE_REQUIRED", "Authoritative bank reference is required");
        if (bankReference.length() < 6) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_BANK_REFERENCE_INVALID",
                    "Bank reference must contain at least 6 characters");
        }
        if (receipts.bankReferenceExists(bankReference)) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_BANK_REFERENCE_ALREADY_USED",
                    "This bank transaction reference has already been reconciled");
        }
        String note = optionalText(request.note(), 500);
        if (!"AMOUNT_MATCHED".equalsIgnoreCase(receipt.ocrStatus()) && note == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_OVERRIDE_NOTE_REQUIRED",
                    "A review note is required when approving an OCR mismatch or unreadable receipt");
        }
        if (!BillingBalanceTopUpService.TOP_UP_SOURCE_TYPE.equalsIgnoreCase(
                billingWrites.findInvoiceSourceType(receipt.billingInvoiceId()))) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_INVOICE_INVALID",
                    "Receipt is not attached to a balance top-up invoice");
        }

        String metadata = json(Map.of(
                "source", "instapay_reconciliation",
                "receiptId", receipt.receiptId(),
                "bankReference", bankReference,
                "actorName", actorName,
                "ocrStatus", receipt.ocrStatus()
        ));
        String settlementKey = "instapay-receipt:" + receipt.receiptId();
        long paymentId = billingWrites.createBillingPayment(
                receipt.companyId(),
                receipt.billingAccountId(),
                "INSTAPAY",
                "INSTAPAY",
                confirmedAmount,
                receipt.currencyCode(),
                "ALLOCATED",
                bankReference,
                settlementKey,
                metadata
        );
        long allocationId = billingWrites.createBillingPaymentAllocation(
                paymentId,
                receipt.billingInvoiceId(),
                confirmedAmount,
                receipt.currencyCode()
        );
        billingWrites.updateBillingPaymentReconciliationFields(
                paymentId,
                confirmedAmount,
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                confirmedAmount,
                receipt.currencyCode(),
                "INSTAPAY_BANK",
                bankReference,
                "RECONCILED",
                metadata
        );

        int attemptUpdated = billingWrites.completePaymentAttempt(
                "INSTAPAY",
                "INSTAPAY-" + receipt.billingInvoiceId(),
                "SUCCEEDED",
                metadata,
                bankReference,
                null,
                null
        );
        if (attemptUpdated != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_ATTEMPT_NOT_PENDING",
                    "InstaPay payment attempt is missing or no longer pending");
        }
        billingWrites.updateInvoicePaymentProjection(
                receipt.billingInvoiceId(),
                "paid",
                confirmedAmount,
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                Instant.now(),
                metadata
        );

        BillingBalanceCreditRequest credit = new BillingBalanceCreditRequest();
        credit.setAmount(confirmedAmount);
        credit.setCurrencyCode(receipt.currencyCode());
        credit.setTransactionType("TOP_UP");
        credit.setFundingSource("BANK_TRANSFER_TOP_UP");
        credit.setCreditReason("CUSTOMER_PREPAYMENT");
        credit.setReference("instapay:" + bankReference);
        credit.setIdempotencyKey(settlementKey);
        credit.setDescription("Reconciled InstaPay company balance top-up");
        credit.setNote(note);
        credit.setApprovalStatus("APPROVED");
        BillingBalanceCreditResponse credited = billingBalanceService.creditBalance(receipt.companyId(), credit, actorName);

        ReceiptSnapshot approved;
        try {
            approved = receipts.approve(
                    receipt.receiptId(),
                    confirmedAmount,
                    bankReference,
                    paymentId,
                    allocationId,
                    credited.getBillingAccountLedgerId(),
                    actorName,
                    note
            );
        } catch (DuplicateKeyException conflict) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_BANK_REFERENCE_ALREADY_USED",
                    "This bank transaction reference has already been reconciled");
        }
        if (approved == null) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_RECEIPT_ALREADY_DECIDED",
                    "Receipt was already reconciled by another reviewer");
        }
        metrics.decisionApplied("APPROVE", false);
        return response(approved, false);
    }

    private DecisionResponse reject(ReceiptSnapshot receipt, String actorName, String note) {
        String metadata = json(Map.of(
                "source", "instapay_reconciliation",
                "receiptId", receipt.receiptId(),
                "decision", "REJECT",
                "actorName", actorName,
                "note", note
        ));
        int attemptUpdated = billingWrites.completePaymentAttempt(
                "INSTAPAY",
                "INSTAPAY-" + receipt.billingInvoiceId(),
                "FAILED",
                metadata,
                null,
                "INSTAPAY_RECEIPT_REJECTED",
                note
        );
        if (attemptUpdated != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_ATTEMPT_NOT_PENDING",
                    "InstaPay payment attempt is missing or no longer pending");
        }
        billingWrites.updateInvoicePaymentProjection(
                receipt.billingInvoiceId(),
                "void",
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                null,
                metadata
        );
        ReceiptSnapshot rejected = receipts.reject(receipt.receiptId(), actorName, note);
        if (rejected == null) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_RECEIPT_ALREADY_DECIDED",
                    "Receipt was already reconciled by another reviewer");
        }
        metrics.decisionApplied("REJECT", false);
        return response(rejected, false);
    }

    private DecisionResponse replayOrConflict(ReceiptSnapshot receipt, DecisionRequest request, String decision) {
        if ("APPROVE".equals(decision) && "APPROVED".equalsIgnoreCase(receipt.reconciliationStatus())) {
            BigDecimal amount = request.confirmedAmount() == null ? null : request.confirmedAmount().setScale(2, RoundingMode.HALF_UP);
            String reference = request.bankReference() == null ? null : request.bankReference().trim();
            if (amount != null && amount.compareTo(receipt.verifiedAmount()) == 0
                    && reference != null && reference.equalsIgnoreCase(receipt.bankReference())) {
                metrics.decisionApplied("APPROVE", true);
                return response(receipt, true);
            }
        }
        if ("REJECT".equals(decision) && "REJECTED".equalsIgnoreCase(receipt.reconciliationStatus())) {
            metrics.decisionApplied("REJECT", true);
            return response(receipt, true);
        }
        throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_RECEIPT_ALREADY_DECIDED",
                "Receipt has already been reconciled with a different decision");
    }

    private ReceiptSnapshot requireReceipt(ReceiptSnapshot receipt) {
        if (receipt == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BILLING_INSTAPAY_RECEIPT_NOT_FOUND", "InstaPay receipt not found");
        }
        return receipt;
    }

    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) return null;
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(normalized)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_STATUS_INVALID", "Unsupported reconciliation status");
        }
        return normalized;
    }

    private String requiredDecision(String value) {
        String decision = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("APPROVE", "REJECT").contains(decision)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_DECISION_INVALID", "Decision must be APPROVE or REJECT");
        }
        return decision;
    }

    private BigDecimal money(BigDecimal value, String code) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "Confirmed amount must be positive");
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private String requiredNote(String value) {
        return requiredText(value, 500, "BILLING_INSTAPAY_REJECTION_NOTE_REQUIRED", "Rejection note is required");
    }

    private String requiredText(String value, int maxLength, String code, String message) {
        String result = optionalText(value, maxLength);
        if (result == null) throw new ApiException(HttpStatus.BAD_REQUEST, code, message);
        return result;
    }

    private String optionalText(String value, int maxLength) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (result.length() > maxLength || result.chars().anyMatch(Character::isISOControl)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_FIELD_INVALID", "Receipt review metadata is invalid");
        }
        return result;
    }

    private DecisionResponse response(ReceiptSnapshot receipt, boolean replay) {
        return new DecisionResponse(
                receipt.receiptId(),
                receipt.companyId(),
                receipt.billingInvoiceId(),
                receipt.reconciliationStatus(),
                receipt.verifiedAmount(),
                receipt.currencyCode(),
                receipt.bankReference(),
                receipt.billingPaymentId(),
                receipt.billingPaymentAllocationId(),
                receipt.billingAccountLedgerId(),
                replay,
                receipt.reconciledAt()
        );
    }

    private ReviewItem reviewItem(ReceiptReviewItem item) {
        return new ReviewItem(
                item.receiptId(), item.companyId(), item.companyName(), item.branchId(), item.branchName(),
                item.billingInvoiceId(), item.expectedAmount(), item.extractedAmount(), item.verifiedAmount(),
                item.currencyCode(), item.ocrStatus(), item.ocrConfidence(), item.receiptReference(),
                item.bankReference(), item.reconciliationStatus(), item.fileName(), item.fileContentType(),
                item.note(), item.submittedBy(), item.submittedAt(), item.reconciledBy(), item.reconciledAt(),
                item.reconciliationNote(), item.billingAccountLedgerId()
        );
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize InstaPay reconciliation metadata", error);
        }
    }
}
