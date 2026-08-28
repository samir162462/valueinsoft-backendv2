package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations.AccountSnapshot;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations.SummaryAmounts;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.BranchUsageItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.LedgerItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.Page;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.PaymentItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.Summary;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;

@Service
public class CompanySubscriptionOperationsService {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Africa/Cairo");
    private static final Set<String> DIRECTIONS = Set.of("CREDIT", "DEBIT");
    private static final Set<String> PAYMENT_KINDS = Set.of("TOP_UP", "SUBSCRIPTION");

    private final DbCompanySubscriptionOperations repository;
    private final AuthorizationService authorizationService;

    public CompanySubscriptionOperationsService(DbCompanySubscriptionOperations repository,
                                                AuthorizationService authorizationService) {
        this.repository = repository;
        this.authorizationService = authorizationService;
    }

    @Transactional(readOnly = true)
    public Summary summary(String principalName,
                           int companyId,
                           LocalDate from,
                           LocalDate to,
                           String currencyCode) {
        authorize(principalName, companyId);
        DateRange range = dateRange(from, to);
        String currency = currency(currencyCode);
        AccountSnapshot account = repository.findAccount(companyId, currency);
        SummaryAmounts amounts = repository.findSummaryAmounts(
                companyId, currency, range.fromTimestamp(), range.toExclusiveTimestamp());
        return new Summary(
                companyId,
                currency,
                account == null ? "NOT_CONFIGURED" : normalize(account.status()),
                account == null ? zero() : money(account.availableBalance()),
                amounts.settledTopUps(),
                amounts.totalCredits(),
                amounts.subscriptionDeductions(),
                amounts.directProviderPayments(),
                amounts.outstandingAmount(),
                amounts.activeBranches(),
                amounts.totalBranches(),
                amounts.upcomingRenewals(),
                amounts.attentionItems(),
                range.from(),
                range.to(),
                new Timestamp(System.currentTimeMillis())
        );
    }

    @Transactional(readOnly = true)
    public Page<LedgerItem> ledger(String principalName,
                                   int companyId,
                                   LocalDate from,
                                   LocalDate to,
                                   String currencyCode,
                                   String direction,
                                   String transactionType,
                                   Integer branchId,
                                   String search,
                                   Integer page,
                                   Integer size) {
        authorize(principalName, companyId);
        validateBranch(companyId, branchId);
        DateRange range = dateRange(from, to);
        return repository.findLedger(
                companyId,
                currency(currencyCode),
                range.fromTimestamp(),
                range.toExclusiveTimestamp(),
                optionalEnum(direction, DIRECTIONS, "BILLING_DIRECTION_INVALID"),
                optionalCode(transactionType),
                branchId,
                search,
                page(page),
                size(size)
        );
    }

    @Transactional(readOnly = true)
    public Page<PaymentItem> payments(String principalName,
                                      int companyId,
                                      LocalDate from,
                                      LocalDate to,
                                      String currencyCode,
                                      String status,
                                      String kind,
                                      Integer branchId,
                                      String search,
                                      Integer page,
                                      Integer size) {
        authorize(principalName, companyId);
        validateBranch(companyId, branchId);
        DateRange range = dateRange(from, to);
        return repository.findPayments(
                companyId,
                currency(currencyCode),
                range.fromTimestamp(),
                range.toExclusiveTimestamp(),
                optionalCode(status),
                optionalEnum(kind, PAYMENT_KINDS, "BILLING_PAYMENT_KIND_INVALID"),
                branchId,
                search,
                page(page),
                size(size)
        );
    }

    @Transactional(readOnly = true)
    public Page<BranchUsageItem> branches(String principalName,
                                          int companyId,
                                          String currencyCode,
                                          String status,
                                          String search,
                                          Integer page,
                                          Integer size) {
        authorize(principalName, companyId);
        return repository.findBranchUsage(
                companyId,
                currency(currencyCode),
                optionalCode(status),
                search,
                page(page),
                size(size)
        );
    }

    private void authorize(String principalName, int companyId) {
        authorizationService.assertAuthenticatedCapability(
                principalName,
                companyId,
                null,
                "company.settings.read"
        );
    }

    private void validateBranch(int companyId, Integer branchId) {
        if (branchId != null && !repository.branchBelongsToCompany(companyId, branchId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_BRANCH_SCOPE_INVALID", "Branch does not belong to company");
        }
    }

    private DateRange dateRange(LocalDate from, LocalDate to) {
        LocalDate resolvedTo = to == null ? LocalDate.now(BUSINESS_ZONE) : to;
        LocalDate resolvedFrom = from == null ? resolvedTo.minusDays(89) : from;
        if (resolvedFrom.isAfter(resolvedTo)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_DATE_RANGE_INVALID", "from must be on or before to");
        }
        return new DateRange(resolvedFrom, resolvedTo);
    }

    private String currency(String value) {
        String normalized = value == null || value.isBlank() ? "EGP" : normalize(value);
        if ("LE".equals(normalized)) {
            normalized = "EGP";
        }
        if (!"EGP".equals(normalized)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_CURRENCY_NOT_ENABLED", "Only EGP billing is enabled");
        }
        return normalized;
    }

    private String optionalEnum(String value, Set<String> allowed, String errorCode) {
        String normalized = optionalCode(value);
        if (normalized != null && !allowed.contains(normalized)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "Unsupported filter value");
        }
        return normalized;
    }

    private String optionalCode(String value) {
        return value == null || value.isBlank() ? null : normalize(value);
    }

    private String normalize(String value) {
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private int page(Integer value) {
        return value == null || value < 1 ? 1 : value;
    }

    private int size(Integer value) {
        return value == null || value < 1 ? DEFAULT_PAGE_SIZE : Math.min(value, MAX_PAGE_SIZE);
    }

    private BigDecimal money(BigDecimal value) {
        return value == null ? zero() : value.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal zero() {
        return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    private record DateRange(LocalDate from, LocalDate to) {
        private Timestamp fromTimestamp() {
            return Timestamp.from(from.atStartOfDay(BUSINESS_ZONE).toInstant());
        }

        private Timestamp toExclusiveTimestamp() {
            return Timestamp.from(to.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant());
        }
    }
}
