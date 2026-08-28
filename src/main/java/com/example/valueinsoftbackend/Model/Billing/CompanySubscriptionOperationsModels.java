package com.example.valueinsoftbackend.Model.Billing;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;

public final class CompanySubscriptionOperationsModels {

    private CompanySubscriptionOperationsModels() {
    }

    public record Summary(
            int companyId,
            String currencyCode,
            String accountStatus,
            BigDecimal availableBalance,
            BigDecimal settledTopUps,
            BigDecimal totalCredits,
            BigDecimal subscriptionBalanceDeductions,
            BigDecimal directProviderPayments,
            BigDecimal outstandingAmount,
            int activeBranches,
            int totalBranches,
            int upcomingRenewals,
            int attentionItems,
            LocalDate fromDate,
            LocalDate toDate,
            Timestamp generatedAt
    ) {
    }

    public record LedgerItem(
            long ledgerId,
            Timestamp occurredAt,
            String transactionType,
            String direction,
            BigDecimal amount,
            String currencyCode,
            BigDecimal balanceBefore,
            BigDecimal balanceAfter,
            Integer branchId,
            String branchName,
            Long invoiceId,
            String invoiceNumber,
            String referenceType,
            String referenceId,
            String fundingSource,
            String description
    ) {
    }

    public record PaymentItem(
            long paymentAttemptId,
            long invoiceId,
            String invoiceNumber,
            String paymentKind,
            Integer branchId,
            String branchName,
            String providerCode,
            String status,
            BigDecimal requestedAmount,
            BigDecimal settledAmount,
            String currencyCode,
            String externalOrderId,
            String externalPaymentReference,
            String invoiceStatus,
            String reconciliationStatus,
            String failureCode,
            String failureMessage,
            Timestamp attemptedAt,
            Timestamp completedAt
    ) {
    }

    public record BranchUsageItem(
            int branchId,
            String branchName,
            Long subscriptionId,
            String priceCode,
            String packageName,
            String billingInterval,
            String subscriptionStatus,
            String entitlementStatus,
            LocalDate periodStart,
            LocalDate periodEnd,
            Long invoiceId,
            String invoiceNumber,
            String invoiceStatus,
            BigDecimal invoiceTotal,
            BigDecimal amountPaid,
            BigDecimal amountDue,
            BigDecimal balanceFundedAmount,
            BigDecimal providerFundedAmount,
            Timestamp lastPaymentAt,
            LocalDate nextRenewalDate
    ) {
    }

    public record Page<T>(
            List<T> items,
            int page,
            int size,
            long totalItems,
            int totalPages
    ) {
    }
}
