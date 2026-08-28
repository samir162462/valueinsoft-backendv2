package com.example.valueinsoftbackend.Model.Billing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class BillingInstaPayAdminModels {

    private BillingInstaPayAdminModels() {
    }

    public record DecisionRequest(
            String decision,
            BigDecimal confirmedAmount,
            String bankReference,
            String note
    ) {
    }

    public record DecisionResponse(
            long receiptId,
            int companyId,
            long billingInvoiceId,
            String reconciliationStatus,
            BigDecimal verifiedAmount,
            String currencyCode,
            String bankReference,
            Long billingPaymentId,
            Long billingPaymentAllocationId,
            Long billingAccountLedgerId,
            boolean idempotentReplay,
            Instant reconciledAt
    ) {
    }

    public record ReviewItem(
            long receiptId,
            int companyId,
            String companyName,
            int branchId,
            String branchName,
            long billingInvoiceId,
            BigDecimal expectedAmount,
            BigDecimal extractedAmount,
            BigDecimal verifiedAmount,
            String currencyCode,
            String ocrStatus,
            BigDecimal ocrConfidence,
            String receiptReference,
            String bankReference,
            String reconciliationStatus,
            String fileName,
            String fileContentType,
            String note,
            String submittedBy,
            Instant submittedAt,
            String reconciledBy,
            Instant reconciledAt,
            String reconciliationNote,
            Long billingAccountLedgerId
    ) {
    }

    public record ReviewPageResponse(
            List<ReviewItem> items,
            int page,
            int size,
            long totalItems,
            int totalPages
    ) {
    }

    public record ProofUrlResponse(long receiptId, String url) {
    }
}
