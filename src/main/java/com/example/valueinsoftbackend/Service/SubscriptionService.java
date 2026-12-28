package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.Config.BillingProperties;
import com.example.valueinsoftbackend.Service.billing.BillingAccountService;
import com.example.valueinsoftbackend.Service.billing.BillingEntitlementService;
import com.example.valueinsoftbackend.Service.billing.BillingInvoicePaymentService;
import com.example.valueinsoftbackend.Service.branch.BranchSubscriptionService;
import com.example.valueinsoftbackend.Service.payment.PaymentAttemptService;
import com.example.valueinsoftbackend.Service.payment.PaymentProvider;
import com.example.valueinsoftbackend.Service.payment.PaymentProviderResolver;
import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.example.valueinsoftbackend.DatabaseRequests.DbModernSubscription;
import com.example.valueinsoftbackend.DatabaseRequests.DbTenants;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.AppModel.AppModelSubscription;
import com.example.valueinsoftbackend.Model.Billing.BranchBillingCheckoutCandidate;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentInitiationRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentInitiationResponse;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.Configuration.TenantConfig;
import com.example.valueinsoftbackend.Model.Request.CreateSubscriptionRequest;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
@Slf4j
public class SubscriptionService {
    private static final BigDecimal EGP_BRANCH_FEE = BigDecimal.valueOf(500L);

    public record BranchBillingProvisioning(
            long branchSubscriptionId,
            boolean paymentRequired,
            String status
    ) {
    }

    private final DbModernSubscription dbModernSubscription;
    private final DbBillingWriteModels dbBillingWriteModels;
    private final DbCompany dbCompany;
    private final DbBranch dbBranch;
    private final DbTenants dbTenants;
    private final BillingAccountService billingAccountService;
    private final InvoiceService invoiceService;
    private final PaymentAttemptService paymentAttemptService;
    private final BranchSubscriptionService branchSubscriptionService;
    private final BillingEntitlementService billingEntitlementService;
    private final PaymentProviderResolver paymentProviderResolver;
    private final BillingInvoicePaymentService billingInvoicePaymentService;
    private final BillingProperties billingProperties;
    private final BusinessPackageCatalogService businessPackageCatalogService;

    public SubscriptionService(DbModernSubscription dbModernSubscription,
                               DbBillingWriteModels dbBillingWriteModels,
                               DbCompany dbCompany,
                               DbBranch dbBranch,
                               DbTenants dbTenants,
                               BillingAccountService billingAccountService,
                               InvoiceService invoiceService,
                               PaymentAttemptService paymentAttemptService,
                               BranchSubscriptionService branchSubscriptionService,
                               BillingEntitlementService billingEntitlementService,
                               PaymentProviderResolver paymentProviderResolver,
                               BillingInvoicePaymentService billingInvoicePaymentService,
                               BillingProperties billingProperties,
                               BusinessPackageCatalogService businessPackageCatalogService) {
        this.dbModernSubscription = dbModernSubscription;
        this.dbBillingWriteModels = dbBillingWriteModels;
        this.dbCompany = dbCompany;
        this.dbBranch = dbBranch;
        this.dbTenants = dbTenants;
        this.billingAccountService = billingAccountService;
        this.invoiceService = invoiceService;
        this.paymentAttemptService = paymentAttemptService;
        this.branchSubscriptionService = branchSubscriptionService;
        this.billingEntitlementService = billingEntitlementService;
        this.paymentProviderResolver = paymentProviderResolver;
        this.billingInvoicePaymentService = billingInvoicePaymentService;
        this.billingProperties = billingProperties;
        this.businessPackageCatalogService = businessPackageCatalogService;
    }

    private int paymentGraceDays() {
        return Math.max(0, billingProperties.getDunningGraceDays());
    }

    public List<AppModelSubscription> getBranchSubscription(int branchId) {
        return dbModernSubscription.getBranchSubscriptions(branchId);
    }

    @Transactional
    public String addBranchSubscription(CreateSubscriptionRequest request, String actorUserName) {
        validateSubscription(request);
        PaymentProvider paymentProvider = paymentProviderResolver.getActiveProvider();
        Branch branch = dbBranch.getBranchById(request.getBranchId());
        Company company = requireCompany(branch.getBranchOfCompanyId());
        long billingAccountId = billingAccountService.ensureBillingAccount(company);
        BigDecimal initialAmountPaid = request.getAmountPaid() == null ? BigDecimal.ZERO : request.getAmountPaid();
        long branchSubscriptionId = dbModernSubscription.createBranchSubscription(
                billingAccountId,
                company.getCompanyId(),
                request.getBranchId(),
                company.getPlan(),
                request.getAmountToPay(),
                Date.valueOf(request.getStartTime()),
                Date.valueOf(request.getEndTime()),
                actorUserName
        );
        long invoiceId = invoiceService.ensureBranchSubscriptionInvoice(
                billingAccountId,
                branchSubscriptionId,
                normalizeCurrency(company.getCurrency()),
                request.getAmountToPay(),
                initialAmountPaid,
                "Branch subscription for " + branch.getBranchName()
        );
        int providerOrderId = paymentProvider.createProviderOrder((int) branchSubscriptionId, request.getBranchId(), request.getAmountToPay());
        paymentAttemptService.ensureCreatedAttempt(
                invoiceId,
                paymentProvider.getProviderCode(),
                String.valueOf(providerOrderId),
                request.getAmountToPay(),
                normalizeCurrency(company.getCurrency()),
                "{\"branchSubscriptionId\":" + branchSubscriptionId + ",\"branchId\":" + request.getBranchId() + "}",
                "{\"providerOrderId\":" + providerOrderId + "}"
        );
        billingEntitlementService.recordPendingPayment(request.getBranchId(), branchSubscriptionId, invoiceId);

        log.info(
                "Created modern branch subscription {} for branch {} with provider {} order {}",
                branchSubscriptionId,
                request.getBranchId(),
                paymentProvider.getProviderCode(),
                providerOrderId
        );
        return "the Add BranchSubscription Added Successfully : " + request.getBranchId();
    }

    @Transactional
    public void markBranchSubscriptionStatusSuccess(int orderId) {
        TenantSqlIdentifiers.requirePositive(orderId, "orderId");
        PaymentProvider paymentProvider = paymentProviderResolver.getActiveProvider();
        String externalOrderId = String.valueOf(orderId);
        paymentAttemptService.markSucceeded(
                paymentProvider.getProviderCode(),
                externalOrderId,
                "{\"orderId\":" + orderId + "}",
                externalOrderId
        );
        invoiceService.markPaidByExternalOrderId(paymentProvider.getProviderCode(), externalOrderId);
        branchSubscriptionService.markPaidByExternalOrderId(paymentProvider.getProviderCode(), externalOrderId);
        Integer branchId = dbModernSubscription.getBranchIdByExternalOrderId(paymentProvider.getProviderCode(), externalOrderId);
        if (branchId != null) {
            billingEntitlementService.recordActivated(branchId, externalOrderId);
            Map<String, Object> activeState = dbModernSubscription.getBranchActiveState(branchId, paymentGraceDays());
            if (activeState != null && Boolean.TRUE.equals(activeState.get("active"))) {
                Branch branch = dbBranch.getBranchById(branchId);
                businessPackageCatalogService.completeTenantOnboardingAfterBilling(
                        branch.getBranchOfCompanyId(),
                        branchId
                );
            }
        }
        log.info("Marked modern branch subscription as paid for provider order {}", orderId);
    }

    public static boolean isUatEnvironment(Map<String, String> env) {
        return "4ce22a02-55c3-4485-810e-f39fc757d450".equals(env.get("RAILWAY_PROJECT_ID"))
                && "892841a9-e92f-4d92-9650-491dce348e76".equals(env.get("RAILWAY_ENVIRONMENT_ID"));
    }

    static boolean pilotAccess(Map<String, String> env, long company, long branch, java.time.LocalDate date) {
        return isUatEnvironment(env) && company == 1 && branch == 1
                && !date.isBefore(java.time.LocalDate.of(2026,12,6))
                && date.isBefore(java.time.LocalDate.of(2026,12,21));
    }

    public Map<String, Object> isActive(int branchId) {
        Branch branch = dbBranch.getBranchById(branchId);
        TenantConfig tenant = dbTenants.getTenantById(branch.getBranchOfCompanyId());
        if (tenant != null && "suspended".equalsIgnoreCase(tenant.getStatus())) {
            Map<String, Object> details = dbModernSubscription.getBranchActiveState(branchId, paymentGraceDays());
            if (details == null) {
                details = new java.util.HashMap<>();
            }
            details.put("active", false);
            details.put("status", "SUSPENDED");
            details.put("tenantStatus", "suspended");
            details.put("blockReason", "tenant_suspended");
            details.put("message", "Company is suspended by platform admin");
            return details;
        }

        Map<String, Object> details = dbModernSubscription.getBranchActiveState(branchId, paymentGraceDays());
        if (details != null && tenant != null) {
            // Non-financial access for the synthetic pilot only. Suspension above always wins.
            if (!Boolean.TRUE.equals(details.get("active"))
                    && pilotAccess(System.getenv(), branch.getBranchOfCompanyId(), branchId,
                            java.time.LocalDate.now(java.time.ZoneOffset.UTC))) {
                details.put("active", true);
                details.put("accessReason", "UAT_PILOT");
                details.put("accessExpiresExclusive", "2026-12-21");
            }
            details.put("tenantStatus", tenant.getStatus());
        }
        return details;
    }

    @Transactional
    public BillingPaymentInitiationResponse initiateBranchPayment(int branchId,
                                                                  BillingPaymentInitiationRequest request,
                                                                  String actorUserName) {
        BranchBillingCheckoutCandidate candidate = requireBranchCheckoutCandidate(branchId);
        return billingInvoicePaymentService.initiatePayment(candidate.getBillingInvoiceId(), request, actorUserName);
    }

    @Transactional
    public BranchBillingProvisioning ensurePendingBranchSubscription(int branchId, String actorUserName) {
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        Map<String, Object> state = dbModernSubscription.getBranchActiveState(branchId, paymentGraceDays());
        if (state != null && Boolean.TRUE.equals(state.get("active"))) {
            return new BranchBillingProvisioning(0L, false, "active");
        }

        long branchSubscriptionId = createDefaultPayableBranchSubscription(branchId, actorUserName);
        return new BranchBillingProvisioning(branchSubscriptionId, true, "pending_payment");
    }

    private BranchBillingCheckoutCandidate requireBranchCheckoutCandidate(int branchId) {
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        BranchBillingCheckoutCandidate candidate = dbBillingWriteModels.findBranchCheckoutCandidate(branchId);
        if (candidate == null && shouldCreateCheckoutRecoverySubscription(branchId)) {
            createDefaultPayableBranchSubscription(branchId, "System");
            candidate = dbBillingWriteModels.findBranchCheckoutCandidate(branchId);
        }
        if (candidate == null) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "BRANCH_BILLING_CHECKOUT_NOT_AVAILABLE",
                    "No payable branch billing record is available for checkout"
            );
        }
        if (!"open".equalsIgnoreCase(candidate.getInvoiceStatus())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "BRANCH_BILLING_INVOICE_NOT_OPEN",
                    "Only open branch billing invoices can start checkout"
            );
        }
        if (candidate.getDueAmount() == null || candidate.getDueAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "BRANCH_BILLING_AMOUNT_NOT_DUE",
                    "No unpaid branch billing amount is available for checkout"
            );
        }
        return candidate;
    }

    private boolean shouldCreateCheckoutRecoverySubscription(int branchId) {
        if (!dbModernSubscription.hasBranchSubscriptionRecords(branchId)) {
            return true;
        }

        Map<String, Object> branchActiveState = dbModernSubscription.getBranchActiveState(branchId, paymentGraceDays());
        return branchActiveState == null || !Boolean.TRUE.equals(branchActiveState.get("active"));
    }

    private long createDefaultPayableBranchSubscription(int branchId, String actorUserName) {
        Branch branch = dbBranch.getBranchById(branchId);
        Company company = requireCompany(branch.getBranchOfCompanyId());
        long billingAccountId = billingAccountService.ensureBillingAccount(company);
        BigDecimal amountToPay = resolveDefaultBranchSubscriptionAmount(company);
        LocalDate startDate = LocalDate.now();
        LocalDate endDate = startDate.plusDays(30);

        DbModernSubscription.PendingSubscription pendingSubscription = dbModernSubscription.ensurePendingBranchSubscription(
                billingAccountId,
                company.getCompanyId(),
                branchId,
                company.getPlan(),
                amountToPay,
                Date.valueOf(startDate),
                Date.valueOf(endDate),
                actorUserName
        );
        long branchSubscriptionId = pendingSubscription.branchSubscriptionId();
        long invoiceId = invoiceService.ensureBranchSubscriptionInvoice(
                billingAccountId,
                branchSubscriptionId,
                normalizeCurrency(company.getCurrency()),
                amountToPay,
                BigDecimal.ZERO,
                "Branch subscription for " + branch.getBranchName()
        );
        if (pendingSubscription.created()) {
            billingEntitlementService.recordPendingPayment(branchId, branchSubscriptionId, invoiceId);
        }

        log.info(
                "Ensured default payable branch subscription {} for branch {}",
                branchSubscriptionId,
                branchId
        );
        return branchSubscriptionId;
    }

    static BigDecimal resolveDefaultBranchSubscriptionAmount(Company company) {
        // The EGP subscription is per branch, independent of the company plan price.
        if ("EGP".equals(normalizeCurrency(company.getCurrency()))) {
            return EGP_BRANCH_FEE;
        }
        if (company.getEstablishPrice() > 0) {
            return BigDecimal.valueOf(company.getEstablishPrice());
        }
        return BigDecimal.valueOf(500L);
    }

    private void validateSubscription(CreateSubscriptionRequest request) {
        if (request.getEndTime().isBefore(request.getStartTime())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SUBSCRIPTION_DATE_RANGE_INVALID", "endTime must be on or after startTime");
        }
        if (request.getAmountPaid() != null && request.getAmountPaid().compareTo(request.getAmountToPay()) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SUBSCRIPTION_AMOUNT_INVALID", "amountPaid cannot be greater than amountToPay");
        }
    }

    private Company requireCompany(int companyId) {
        Company company = dbCompany.getCompanyById(companyId);
        if (company == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND", "Company not found");
        }
        return company;
    }

    private static String normalizeCurrency(String currency) {
        if (currency == null || currency.isBlank()) {
            return "EGP";
        }

        String normalized = currency.trim();
        if ("le".equalsIgnoreCase(normalized) || "egp".equalsIgnoreCase(normalized)) {
            return "EGP";
        }

        return normalized.toUpperCase();
    }
}
