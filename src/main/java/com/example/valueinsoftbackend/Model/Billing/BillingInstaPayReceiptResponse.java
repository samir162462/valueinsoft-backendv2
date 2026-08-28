package com.example.valueinsoftbackend.Model.Billing;

import java.math.BigDecimal;
import java.time.Instant;

public record BillingInstaPayReceiptResponse(
        long receiptId,
        int companyId,
        int branchId,
        long billingInvoiceId,
        long billingPaymentAttemptId,
        BigDecimal expectedAmount,
        BigDecimal extractedAmount,
        String currencyCode,
        String ocrStatus,
        BigDecimal ocrConfidence,
        String receiptReference,
        String reconciliationStatus,
        boolean idempotentReplay,
        Instant submittedAt
) {
}
