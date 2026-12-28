package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Client;
import com.example.valueinsoftbackend.Model.Product;
import com.example.valueinsoftbackend.Model.Configuration.ConfigurationAdminUserSummary;
import com.example.valueinsoftbackend.Model.Configuration.EffectiveModuleConfig;
import com.example.valueinsoftbackend.Model.Configuration.ResolvedWorkflowFlag;
import com.example.valueinsoftbackend.Model.Configuration.TenantAdminPortalConfig;
import com.example.valueinsoftbackend.Model.Configuration.TenantUserGrantOverrideConfig;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformAlertAcknowledgmentItem;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformAlertAcknowledgmentsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformAlertNotificationOutboxPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformAlertSettingsResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformCompaniesPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformCompany360Response;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformCompanyBranchSummary;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformCompanyBranchSubscriptionItem;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformConfigAssignmentsResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformAuditEventsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformTenantBillingWorkflowSummaryResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingDunningRunsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingEntitlementsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingHealthSnapshotResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingManualActionResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingOperationResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingRenewalBacklogPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingRetryInvoiceResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingSubscriptionsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingSummaryResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingInvoicesPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingPaymentAttemptsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingPaymentsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingProviderEventsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformBillingReconciliationPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformClientReceiptsPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformExpensesPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformLifecycleActionResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformMetricsRefreshResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformMetricsStatusResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformOverviewResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformRevenueTrendResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformSupportNoteItem;
import com.example.valueinsoftbackend.fx.model.FxRefreshResult;
import com.example.valueinsoftbackend.fx.model.GlobalFxRateSnapshot;
import com.example.valueinsoftbackend.Model.BranchSettings.BranchSettingDefinitionConfig;
import com.example.valueinsoftbackend.Model.BranchSettings.BranchSettingsBundleResponse;
import com.example.valueinsoftbackend.Model.Request.BranchSettings.BranchSettingsBatchUpdateRequest;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformSupportNotesPageResponse;
import com.example.valueinsoftbackend.Model.PlatformAdmin.PlatformSupplierReceiptsPageResponse;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.CreatePlatformSupportNoteRequest;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.ManualBillingActionRequest;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.PlatformAlertAcknowledgmentRequest;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.PlatformCompanyOwnerUpdateRequest;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.PlatformUserPasswordResetRequest;
import com.example.valueinsoftbackend.Model.Request.PlatformAdmin.PlatformLifecycleActionRequest;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminAlertService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminAuditService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminBillingService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminCompanyService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminConfigurationInspectorService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminFinanceService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminLifecycleService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminMetricsService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminOverviewService;
import com.example.valueinsoftbackend.Service.platform.PlatformSupportService;
import com.example.valueinsoftbackend.Service.inventory.InventoryTemplateMetadataService;
import com.example.valueinsoftbackend.Service.platform.PlatformAdminBranchSettingsService;
import com.example.valueinsoftbackend.fx.service.GlobalFxRateRefreshService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Map;

@RestController
@Validated
@RequestMapping("/api/platform-admin")
public class PlatformAdminController {

    private final PlatformAdminOverviewService platformAdminOverviewService;
    private final PlatformAdminAlertService platformAdminAlertService;
    private final PlatformAdminCompanyService platformAdminCompanyService;
    private final PlatformAdminConfigurationInspectorService platformAdminConfigurationInspectorService;
    private final PlatformAdminLifecycleService platformAdminLifecycleService;
    private final PlatformAdminAuditService platformAdminAuditService;
    private final PlatformAdminBillingService platformAdminBillingService;
    private final PlatformAdminFinanceService platformAdminFinanceService;
    private final PlatformAdminMetricsService platformAdminMetricsService;
    private final GlobalFxRateRefreshService globalFxRateRefreshService;
    private final PlatformSupportService platformSupportService;
    private final InventoryTemplateMetadataService inventoryTemplateMetadataService;
    private final PlatformAdminBranchSettingsService platformAdminBranchSettingsService;

    public PlatformAdminController(PlatformAdminOverviewService platformAdminOverviewService,
                                   PlatformAdminAlertService platformAdminAlertService,
                                   PlatformAdminCompanyService platformAdminCompanyService,
                                   PlatformAdminConfigurationInspectorService platformAdminConfigurationInspectorService,
                                   PlatformAdminLifecycleService platformAdminLifecycleService,
                                   PlatformAdminAuditService platformAdminAuditService,
                                   PlatformAdminBillingService platformAdminBillingService,
                                   PlatformAdminFinanceService platformAdminFinanceService,
                                   PlatformAdminMetricsService platformAdminMetricsService,
                                   GlobalFxRateRefreshService globalFxRateRefreshService,
                                   PlatformSupportService platformSupportService,
                                   InventoryTemplateMetadataService inventoryTemplateMetadataService,
                                   PlatformAdminBranchSettingsService platformAdminBranchSettingsService) {
        this.platformAdminOverviewService = platformAdminOverviewService;
        this.platformAdminAlertService = platformAdminAlertService;
        this.platformAdminCompanyService = platformAdminCompanyService;
        this.platformAdminConfigurationInspectorService = platformAdminConfigurationInspectorService;
        this.platformAdminLifecycleService = platformAdminLifecycleService;
        this.platformAdminAuditService = platformAdminAuditService;
        this.platformAdminBillingService = platformAdminBillingService;
        this.platformAdminFinanceService = platformAdminFinanceService;
        this.platformAdminMetricsService = platformAdminMetricsService;
        this.globalFxRateRefreshService = globalFxRateRefreshService;
        this.platformSupportService = platformSupportService;
        this.inventoryTemplateMetadataService = inventoryTemplateMetadataService;
        this.platformAdminBranchSettingsService = platformAdminBranchSettingsService;
    }

    @GetMapping("/overview")
    public PlatformOverviewResponse getOverview(Principal principal) {
        return platformAdminOverviewService.getOverviewForAuthenticatedUser(principal.getName());
    }

    @GetMapping("/overview/alerts/settings")
    public PlatformAlertSettingsResponse getAlertSettings(Principal principal) {
        return platformAdminAlertService.getAlertSettingsForAuthenticatedUser(principal.getName());
    }

    @GetMapping("/overview/alerts/acknowledgments")
    public PlatformAlertAcknowledgmentsPageResponse getAlertAcknowledgments(Principal principal,
                                                                            @RequestParam(value = "alertKey", required = false) String alertKey,
                                                                            @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                            @RequestParam(value = "branchId", required = false) Integer branchId,
                                                                            @RequestParam(value = "activeOnly", required = false) Boolean activeOnly,
                                                                            @RequestParam(defaultValue = "1") int page,
                                                                            @RequestParam(defaultValue = "20") int size) {
        return platformAdminAlertService.getAcknowledgmentHistoryForAuthenticatedUser(
                principal.getName(),
                alertKey,
                tenantId,
                branchId,
                activeOnly,
                page,
                size
        );
    }

    @GetMapping("/overview/alerts/notifications/outbox")
    public PlatformAlertNotificationOutboxPageResponse getAlertNotificationOutbox(Principal principal,
                                                                                  @RequestParam(value = "alertKey", required = false) String alertKey,
                                                                                  @RequestParam(value = "eventType", required = false) String eventType,
                                                                                  @RequestParam(value = "status", required = false) String status,
                                                                                  @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                                  @RequestParam(value = "branchId", required = false) Integer branchId,
                                                                                  @RequestParam(defaultValue = "1") int page,
                                                                                  @RequestParam(defaultValue = "20") int size) {
        return platformAdminAlertService.getNotificationOutboxForAuthenticatedUser(
                principal.getName(),
                alertKey,
                eventType,
                status,
                tenantId,
                branchId,
                page,
                size
        );
    }

    @PostMapping("/overview/alerts/{alertKey}/acknowledge")
    public PlatformAlertAcknowledgmentItem acknowledgeAlert(Principal principal,
                                                            @PathVariable String alertKey,
                                                            @Valid @RequestBody(required = false) PlatformAlertAcknowledgmentRequest request) {
        return platformAdminAlertService.acknowledgeAlertForAuthenticatedUser(
                principal.getName(),
                alertKey,
                request
        );
    }

    @DeleteMapping("/overview/alerts/{alertKey}/acknowledgment")
    public PlatformAlertAcknowledgmentItem clearAlertAcknowledgment(Principal principal,
                                                                    @PathVariable String alertKey,
                                                                    @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                    @RequestParam(value = "branchId", required = false) Integer branchId,
                                                                    @RequestParam(value = "notify", defaultValue = "false") boolean notify) {
        return platformAdminAlertService.clearAcknowledgmentForAuthenticatedUser(
                principal.getName(),
                alertKey,
                tenantId,
                branchId,
                notify
        );
    }

    @GetMapping("/companies")
    public PlatformCompaniesPageResponse getCompanies(Principal principal,
                                                      @RequestParam(required = false) String search,
                                                      @RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String packageId,
                                                      @RequestParam(required = false) String templateId,
                                                      @RequestParam(required = false) String scope,
                                                      @RequestParam(required = false) String sort,
                                                      @RequestParam(defaultValue = "1") int page,
                                                      @RequestParam(defaultValue = "20") int size) {
        return platformAdminCompanyService.getCompaniesForAuthenticatedUser(
                principal.getName(),
                search,
                status,
                packageId,
                templateId,
                scope,
                sort,
                page,
                size
        );
    }

    @GetMapping("/companies/{tenantId}")
    public PlatformCompany360Response getCompany360(Principal principal,
                                                    @PathVariable int tenantId) {
        return platformAdminCompanyService.getCompany360ForAuthenticatedUser(principal.getName(), tenantId);
    }

    @PutMapping("/companies/{tenantId}/owner")
    public PlatformCompany360Response updateCompanyOwner(Principal principal,
                                                         @PathVariable int tenantId,
                                                         @Valid @RequestBody PlatformCompanyOwnerUpdateRequest request) {
        return platformAdminCompanyService.updateCompanyOwnerForAuthenticatedUser(
                principal.getName(),
                tenantId,
                request.getUserId()
        );
    }

    @GetMapping("/companies/{tenantId}/branches")
    public ArrayList<PlatformCompanyBranchSummary> getCompanyBranches(Principal principal,
                                                                      @PathVariable int tenantId) {
        return platformAdminCompanyService.getCompanyBranchesForAuthenticatedUser(principal.getName(), tenantId);
    }

    @GetMapping("/companies/{tenantId}/users")
    public ArrayList<ConfigurationAdminUserSummary> getCompanyUsers(Principal principal,
                                                                    @PathVariable int tenantId,
                                                                    @RequestParam(value = "branchId", required = false) Integer branchId) {
        return platformAdminCompanyService.getCompanyUsersForAuthenticatedUser(principal.getName(), tenantId, branchId);
    }

    @GetMapping("/companies/{tenantId}/owner-candidates")
    public ArrayList<ConfigurationAdminUserSummary> getCompanyOwnerCandidates(Principal principal,
                                                                              @PathVariable int tenantId) {
        return platformAdminCompanyService.getCompanyOwnerCandidatesForAuthenticatedUser(principal.getName(), tenantId);
    }

    @PutMapping("/users/reset-password")
    public ResponseEntity<String> resetUserPassword(Principal principal,
                                                    @Valid @RequestBody PlatformUserPasswordResetRequest request) {
        String answer = platformAdminCompanyService.resetUserPasswordForAuthenticatedUser(
                principal.getName(),
                request.getUserName(),
                request.getPassword(),
                request.isPasswordResetRequired()
        );
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(answer);
    }

    @GetMapping("/users")
    public ArrayList<ConfigurationAdminUserSummary> getPlatformUsers(Principal principal) {
        return platformAdminCompanyService.getPlatformUsersForAuthenticatedUser(principal.getName());
    }

    @GetMapping("/companies/{tenantId}/subscriptions")
    public ArrayList<PlatformCompanyBranchSubscriptionItem> getCompanyBranchSubscriptions(Principal principal,
                                                                                         @PathVariable int tenantId) {
        return platformAdminCompanyService.getCompanyBranchSubscriptionsForAuthenticatedUser(principal.getName(), tenantId);
    }

    @GetMapping("/companies/{tenantId}/clients")
    public ArrayList<Client> getCompanyClients(Principal principal,
                                               @PathVariable @Positive int tenantId,
                                               @RequestParam(value = "branchId", required = false) @Positive Integer branchId,
                                               @RequestParam(value = "max", required = false) @Positive @Max(1000) Integer max) {
        return platformAdminCompanyService.getCompanyClientsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                max
        );
    }

    @GetMapping("/companies/{tenantId}/products")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.ADMIN_UI,
            owner = "platform-company-360",
            capability = "platform.admin.read",
            dataScope = EndpointOwnership.DataScope.PLATFORM
    )
    public ArrayList<Product> getCompanyProducts(Principal principal,
                                                 @PathVariable @Positive int tenantId,
                                                 @RequestParam(value = "branchId", required = false) @Positive Integer branchId,
                                                 @RequestParam(value = "max", required = false) @Positive @Max(1000) Integer max) {
        return platformAdminCompanyService.getCompanyProductsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                max
        );
    }

    @GetMapping("/companies/{tenantId}/inventory/templates")
    public ArrayList<Map<String, Object>> getCompanyInventoryTemplates(Principal principal,
                                                                       @PathVariable int tenantId) {
        return inventoryTemplateMetadataService.getAdminTemplates(principal.getName(), tenantId);
    }

    @PostMapping("/companies/{tenantId}/inventory/templates/{templateKey}")
    public Map<String, Object> updateCompanyInventoryTemplate(Principal principal,
                                                              @PathVariable int tenantId,
                                                              @PathVariable String templateKey,
                                                              @RequestBody Map<String, Object> request) {
        return inventoryTemplateMetadataService.updateTemplate(principal.getName(), tenantId, templateKey, request);
    }

    @GetMapping("/billing/summary")
    public PlatformBillingSummaryResponse getBillingSummary(Principal principal,
                                                            @RequestParam(value = "packageId", required = false) String packageId) {
        return platformAdminBillingService.getBillingSummaryForAuthenticatedUser(principal.getName(), packageId);
    }

    @GetMapping("/billing/subscriptions")
    public PlatformBillingSubscriptionsPageResponse getBillingSubscriptions(Principal principal,
                                                                            @RequestParam(value = "search", required = false) String search,
                                                                            @RequestParam(value = "status", required = false) String status,
                                                                            @RequestParam(value = "packageId", required = false) String packageId,
                                                                            @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                            @RequestParam(defaultValue = "1") int page,
                                                                            @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getLatestSubscriptionsForAuthenticatedUser(
                principal.getName(),
                search,
                status,
                packageId,
                tenantId,
                page,
                size
        );
    }

    @GetMapping("/billing/invoices")
    public PlatformBillingInvoicesPageResponse getBillingInvoices(Principal principal,
                                                                  @RequestParam(value = "search", required = false) String search,
                                                                  @RequestParam(value = "status", required = false) String status,
                                                                  @RequestParam(value = "providerCode", required = false) String providerCode,
                                                                  @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                  @RequestParam(defaultValue = "1") int page,
                                                                  @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getInvoicesForAuthenticatedUser(
                principal.getName(),
                search,
                status,
                providerCode,
                tenantId,
                page,
                size
        );
    }

    @GetMapping("/billing/payment-attempts")
    public PlatformBillingPaymentAttemptsPageResponse getBillingPaymentAttempts(Principal principal,
                                                                                @RequestParam(value = "search", required = false) String search,
                                                                                @RequestParam(value = "status", required = false) String status,
                                                                                @RequestParam(value = "providerCode", required = false) String providerCode,
                                                                                @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                                @RequestParam(defaultValue = "1") int page,
                                                                                @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getPaymentAttemptsForAuthenticatedUser(
                principal.getName(),
                search,
                status,
                providerCode,
                tenantId,
                page,
                size
        );
    }

    @GetMapping("/billing/payments")
    public PlatformBillingPaymentsPageResponse getBillingPayments(Principal principal,
                                                                  @RequestParam(value = "search", required = false) String search,
                                                                  @RequestParam(value = "status", required = false) String status,
                                                                  @RequestParam(value = "paymentSource", required = false) String paymentSource,
                                                                  @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                  @RequestParam(defaultValue = "1") int page,
                                                                  @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getPaymentsForAuthenticatedUser(
                principal.getName(),
                search,
                status,
                paymentSource,
                tenantId,
                page,
                size
        );
    }

    @GetMapping("/billing/provider-events")
    public PlatformBillingProviderEventsPageResponse getBillingProviderEvents(Principal principal,
                                                                              @RequestParam(value = "search", required = false) String search,
                                                                              @RequestParam(value = "status", required = false) String status,
                                                                              @RequestParam(value = "providerCode", required = false) String providerCode,
                                                                              @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                              @RequestParam(value = "billingInvoiceId", required = false) Long billingInvoiceId,
                                                                              @RequestParam(defaultValue = "1") int page,
                                                                              @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getProviderEventsForAuthenticatedUser(
                principal.getName(),
                search,
                status,
                providerCode,
                tenantId,
                billingInvoiceId,
                page,
                size
        );
    }

    @GetMapping("/billing/dunning-runs")
    public PlatformBillingDunningRunsPageResponse getBillingDunningRuns(Principal principal,
                                                                        @RequestParam(value = "status", required = false) String status,
                                                                        @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                        @RequestParam(defaultValue = "1") int page,
                                                                        @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getDunningRunsForAuthenticatedUser(
                principal.getName(),
                status,
                tenantId,
                page,
                size
        );
    }

    @GetMapping("/billing/renewals/backlog")
    public PlatformBillingRenewalBacklogPageResponse getBillingRenewalBacklog(Principal principal,
                                                                              @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                              @RequestParam(defaultValue = "1") int page,
                                                                              @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getRenewalBacklogForAuthenticatedUser(
                principal.getName(),
                tenantId,
                page,
                size
        );
    }

    @GetMapping("/billing/entitlements")
    public PlatformBillingEntitlementsPageResponse getBillingEntitlements(Principal principal,
                                                                          @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                          @RequestParam(value = "branchId", required = false) Integer branchId,
                                                                          @RequestParam(value = "currentState", required = false) String currentState,
                                                                          @RequestParam(defaultValue = "1") int page,
                                                                          @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getEntitlementsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                currentState,
                page,
                size
        );
    }

    @GetMapping("/billing/health")
    public PlatformBillingHealthSnapshotResponse getBillingHealthSnapshot(Principal principal,
                                                                          @RequestParam(value = "tenantId", required = false) Integer tenantId) {
        return platformAdminBillingService.getBillingHealthSnapshotForAuthenticatedUser(
                principal.getName(),
                tenantId
        );
    }

    @GetMapping("/billing/reconciliation")
    public PlatformBillingReconciliationPageResponse getBillingReconciliation(Principal principal,
                                                                              @RequestParam(value = "status", required = false) String status,
                                                                              @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                                              @RequestParam(defaultValue = "1") int page,
                                                                              @RequestParam(defaultValue = "20") int size) {
        return platformAdminBillingService.getReconciliationForAuthenticatedUser(
                principal.getName(),
                status,
                tenantId,
                page,
                size
        );
    }

    @PostMapping("/billing/renewals/run")
    public PlatformBillingOperationResponse runBillingRenewals(Principal principal) {
        return platformAdminBillingService.runRenewalCycleForAuthenticatedUser(principal.getName());
    }

    @PostMapping("/billing/dunning/run")
    public PlatformBillingOperationResponse runBillingDunning(Principal principal) {
        return platformAdminBillingService.runDunningCycleForAuthenticatedUser(principal.getName());
    }

    @PostMapping("/billing/ai-usage/run")
    public PlatformBillingOperationResponse runAiUsageBilling(Principal principal,
                                                              @RequestParam(value = "month", required = false) String month) {
        java.time.YearMonth billingMonth = month == null || month.isBlank()
                ? null
                : java.time.YearMonth.parse(month.trim());
        return platformAdminBillingService.runAiUsageBillingForAuthenticatedUser(principal.getName(), billingMonth);
    }

    @PostMapping("/billing/invoices/{billingInvoiceId}/retry")
    public PlatformBillingRetryInvoiceResponse retryBillingInvoice(Principal principal,
                                                                   @PathVariable long billingInvoiceId) {
        return platformAdminBillingService.retryInvoiceForAuthenticatedUser(
                principal.getName(),
                billingInvoiceId
        );
    }

    @PostMapping("/billing/invoices/{billingInvoiceId}/manual-payment")
    public PlatformBillingManualActionResponse recordManualBillingPayment(Principal principal,
                                                                          @PathVariable long billingInvoiceId,
                                                                          @Valid @RequestBody ManualBillingActionRequest request) {
        return platformAdminBillingService.recordManualPaymentForAuthenticatedUser(
                principal.getName(),
                billingInvoiceId,
                request
        );
    }

    @PostMapping("/billing/invoices/{billingInvoiceId}/mark-unpaid")
    public PlatformBillingManualActionResponse markBillingInvoiceUnpaid(Principal principal,
                                                                        @PathVariable long billingInvoiceId,
                                                                        @RequestBody(required = false) ManualBillingActionRequest request) {
        return platformAdminBillingService.markInvoiceUnpaidForAuthenticatedUser(
                principal.getName(),
                billingInvoiceId,
                request == null ? new ManualBillingActionRequest() : request
        );
    }

    @PostMapping("/billing/invoices/{billingInvoiceId}/refund")
    public PlatformBillingManualActionResponse refundBillingInvoice(Principal principal,
                                                                    @PathVariable long billingInvoiceId,
                                                                    @RequestBody(required = false) ManualBillingActionRequest request) {
        return platformAdminBillingService.refundInvoiceForAuthenticatedUser(
                principal.getName(),
                billingInvoiceId,
                request == null ? new ManualBillingActionRequest() : request
        );
    }

    @GetMapping("/billing/revenue-trend")
    public PlatformRevenueTrendResponse getRevenueTrend(Principal principal,
                                                        @RequestParam(value = "days", defaultValue = "30") int days,
                                                        @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                        @RequestParam(value = "packageId", required = false) String packageId) {
        return platformAdminMetricsService.getRevenueTrendForAuthenticatedUser(
                principal.getName(),
                days,
                tenantId,
                packageId
        );
    }

    @PostMapping("/metrics/daily/refresh")
    public PlatformMetricsRefreshResponse refreshDailyMetrics(Principal principal,
                                                              @RequestParam(value = "metricDate", required = false)
                                                              @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate metricDate,
                                                              @RequestParam(value = "tenantId", required = false) Integer tenantId) {
        return platformAdminMetricsService.refreshDailyMetricsForAuthenticatedUser(
                principal.getName(),
                metricDate,
                tenantId
        );
    }

    @GetMapping("/metrics/daily/status")
    public PlatformMetricsStatusResponse getDailyMetricsStatus(Principal principal) {
        return platformAdminMetricsService.getMetricsStatusForAuthenticatedUser(principal.getName());
    }

    @GetMapping("/fx/usd-egp/latest")
    public GlobalFxRateSnapshot getLatestUsdEgpRate(Principal principal) {
        return globalFxRateRefreshService.latestValidForAuthenticatedUser(principal.getName()).orElse(null);
    }

    @PostMapping("/fx/usd-egp/refresh")
    public FxRefreshResult refreshUsdEgpRate(Principal principal,
                                             @RequestParam(value = "processCompanies", defaultValue = "true") boolean processCompanies) {
        return globalFxRateRefreshService.manualRefresh(principal.getName(), processCompanies);
    }

    @GetMapping("/companies/{tenantId}/finance/expenses")
    public PlatformExpensesPageResponse getCompanyExpenses(Principal principal,
                                                           @PathVariable int tenantId,
                                                           @RequestParam(value = "branchId", required = false) Integer branchId,
                                                           @RequestParam(defaultValue = "1") int page,
                                                           @RequestParam(defaultValue = "20") int size) {
        return platformAdminFinanceService.getCompanyExpensesForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                page,
                size
        );
    }

    @GetMapping("/companies/{tenantId}/finance/client-receipts")
    public PlatformClientReceiptsPageResponse getCompanyClientReceipts(Principal principal,
                                                                       @PathVariable int tenantId,
                                                                       @RequestParam(value = "branchId", required = false) Integer branchId,
                                                                       @RequestParam(defaultValue = "1") int page,
                                                                       @RequestParam(defaultValue = "20") int size) {
        return platformAdminFinanceService.getCompanyClientReceiptsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                page,
                size
        );
    }

    @GetMapping("/companies/{tenantId}/finance/supplier-receipts")
    public PlatformSupplierReceiptsPageResponse getCompanySupplierReceipts(Principal principal,
                                                                           @PathVariable int tenantId,
                                                                           @RequestParam(value = "branchId", required = false) Integer branchId,
                                                                           @RequestParam(defaultValue = "1") int page,
                                                                           @RequestParam(defaultValue = "20") int size) {
        return platformAdminFinanceService.getCompanySupplierReceiptsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                page,
                size
        );
    }

    @GetMapping("/companies/{tenantId}/config/effective")
    public TenantAdminPortalConfig getCompanyConfigurationEffective(Principal principal,
                                                                    @PathVariable int tenantId,
                                                                    @RequestParam(value = "branchId", required = false) Integer branchId) {
        return platformAdminConfigurationInspectorService.getConfigurationPortalForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId
        );
    }

    @GetMapping("/companies/{tenantId}/config/modules")
    public ArrayList<EffectiveModuleConfig> getCompanyConfigurationModules(Principal principal,
                                                                           @PathVariable int tenantId,
                                                                           @RequestParam(value = "branchId", required = false) Integer branchId) {
        return platformAdminConfigurationInspectorService.getModulesForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId
        );
    }

    @GetMapping("/companies/{tenantId}/config/workflows")
    public ArrayList<ResolvedWorkflowFlag> getCompanyConfigurationWorkflows(Principal principal,
                                                                            @PathVariable int tenantId,
                                                                            @RequestParam(value = "branchId", required = false) Integer branchId) {
        return platformAdminConfigurationInspectorService.getWorkflowFlagsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId
        );
    }

    @GetMapping("/companies/{tenantId}/config/assignments")
    public PlatformConfigAssignmentsResponse getCompanyConfigurationAssignments(Principal principal,
                                                                               @PathVariable int tenantId,
                                                                               @RequestParam(value = "branchId", required = false) Integer branchId) {
        return platformAdminConfigurationInspectorService.getAssignmentsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId
        );
    }

    @GetMapping("/companies/{tenantId}/config/user-overrides")
    public ArrayList<TenantUserGrantOverrideConfig> getCompanyConfigurationUserOverrides(Principal principal,
                                                                                          @PathVariable int tenantId,
                                                                                          @RequestParam(value = "branchId", required = false) Integer branchId) {
        return platformAdminConfigurationInspectorService.getUserOverridesForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId
        );
    }

    @GetMapping("/audit/events")
    public PlatformAuditEventsPageResponse getAuditEvents(Principal principal,
                                                          @RequestParam(value = "targetTenantId", required = false) Integer targetTenantId,
                                                          @RequestParam(value = "targetBranchId", required = false) Integer targetBranchId,
                                                          @RequestParam(value = "actorUserName", required = false) String actorUserName,
                                                          @RequestParam(value = "actionType", required = false) String actionType,
                                                          @RequestParam(value = "resultStatus", required = false) String resultStatus,
                                                          @RequestParam(defaultValue = "1") int page,
                                                          @RequestParam(defaultValue = "20") int size) {
        return platformAdminAuditService.getAuditEventsForAuthenticatedUser(
                principal.getName(),
                targetTenantId,
                targetBranchId,
                actorUserName,
                actionType,
                resultStatus,
                page,
                size
        );
    }

    @GetMapping("/companies/{tenantId}/audit/events")
    public PlatformAuditEventsPageResponse getCompanyAuditEvents(Principal principal,
                                                                 @PathVariable int tenantId,
                                                                 @RequestParam(value = "targetBranchId", required = false) Integer targetBranchId,
                                                                 @RequestParam(value = "actorUserName", required = false) String actorUserName,
                                                                 @RequestParam(value = "actionType", required = false) String actionType,
                                                                 @RequestParam(value = "resultStatus", required = false) String resultStatus,
                                                                 @RequestParam(defaultValue = "1") int page,
                                                                 @RequestParam(defaultValue = "20") int size) {
        return platformAdminAuditService.getAuditEventsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                targetBranchId,
                actorUserName,
                actionType,
                resultStatus,
                page,
                size
        );
    }

    @GetMapping("/support/notes")
    public PlatformSupportNotesPageResponse getSupportNotes(Principal principal,
                                                            @RequestParam(value = "tenantId", required = false) Integer tenantId,
                                                            @RequestParam(value = "branchId", required = false) Integer branchId,
                                                            @RequestParam(value = "noteType", required = false) String noteType,
                                                            @RequestParam(value = "visibility", required = false) String visibility,
                                                            @RequestParam(defaultValue = "1") int page,
                                                            @RequestParam(defaultValue = "20") int size) {
        return platformSupportService.getNotesForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                noteType,
                visibility,
                page,
                size
        );
    }

    @GetMapping("/companies/{tenantId}/support/notes")
    public PlatformSupportNotesPageResponse getCompanySupportNotes(Principal principal,
                                                                   @PathVariable int tenantId,
                                                                   @RequestParam(defaultValue = "1") int page,
                                                                   @RequestParam(defaultValue = "20") int size) {
        return platformSupportService.getTenantNotesForAuthenticatedUser(
                principal.getName(),
                tenantId,
                page,
                size
        );
    }

    @GetMapping("/companies/{tenantId}/billing/workflow")
    public PlatformTenantBillingWorkflowSummaryResponse getCompanyBillingWorkflowSummary(Principal principal,
                                                                                         @PathVariable int tenantId) {
        return platformAdminCompanyService.getTenantBillingWorkflowSummaryForAuthenticatedUser(
                principal.getName(),
                tenantId
        );
    }

    @PostMapping("/support/notes")
    public PlatformSupportNoteItem createSupportNote(Principal principal,
                                                     @Valid @RequestBody CreatePlatformSupportNoteRequest request) {
        return platformSupportService.createNoteForAuthenticatedUser(principal.getName(), request);
    }

    @PostMapping("/companies/{tenantId}/suspend")
    public PlatformLifecycleActionResponse suspendCompany(Principal principal,
                                                          @PathVariable int tenantId,
                                                          @Valid @RequestBody PlatformLifecycleActionRequest request) {
        return platformAdminLifecycleService.suspendCompanyForAuthenticatedUser(
                principal.getName(),
                tenantId,
                request
        );
    }

    @PostMapping("/companies/{tenantId}/resume")
    public PlatformLifecycleActionResponse resumeCompany(Principal principal,
                                                         @PathVariable int tenantId,
                                                         @Valid @RequestBody PlatformLifecycleActionRequest request) {
        return platformAdminLifecycleService.resumeCompanyForAuthenticatedUser(
                principal.getName(),
                tenantId,
                request
        );
    }

    @PostMapping("/branches/{branchId}/lock")
    public PlatformLifecycleActionResponse lockBranch(Principal principal,
                                                      @PathVariable int branchId,
                                                      @Valid @RequestBody PlatformLifecycleActionRequest request) {
        return platformAdminLifecycleService.lockBranchForAuthenticatedUser(
                principal.getName(),
                branchId,
                request
        );
    }

    @PostMapping("/branches/{branchId}/unlock")
    public PlatformLifecycleActionResponse unlockBranch(Principal principal,
                                                        @PathVariable int branchId,
                                                        @Valid @RequestBody PlatformLifecycleActionRequest request) {
        return platformAdminLifecycleService.unlockBranchForAuthenticatedUser(
                principal.getName(),
                branchId,
                request
        );
    }
    @GetMapping("/branch-settings/definitions")
    public ArrayList<BranchSettingDefinitionConfig> getBranchSettingDefinitions(Principal principal) {
        return platformAdminBranchSettingsService.getDefinitionsForAuthenticatedUser(principal.getName());
    }

    @GetMapping("/companies/{tenantId}/branches/{branchId}/settings")
    public BranchSettingsBundleResponse getCompanyBranchSettings(Principal principal,
                                                                @PathVariable int tenantId,
                                                                @PathVariable int branchId) {
        return platformAdminBranchSettingsService.getBranchSettingsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId
        );
    }

    @PostMapping("/companies/{tenantId}/branches/{branchId}/settings")
    public BranchSettingsBundleResponse saveCompanyBranchSettings(Principal principal,
                                                                 @PathVariable int tenantId,
                                                                 @PathVariable int branchId,
                                                                 @Valid @RequestBody BranchSettingsBatchUpdateRequest request) {
        return platformAdminBranchSettingsService.saveBranchSettingsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                request
        );
    }

    @org.springframework.web.bind.annotation.PutMapping("/companies/{tenantId}/branches/{branchId}/settings")
    public BranchSettingsBundleResponse updateCompanyBranchSettings(Principal principal,
                                                                   @PathVariable int tenantId,
                                                                   @PathVariable int branchId,
                                                                   @Valid @RequestBody BranchSettingsBatchUpdateRequest request) {
        return platformAdminBranchSettingsService.saveBranchSettingsForAuthenticatedUser(
                principal.getName(),
                tenantId,
                branchId,
                request
        );
    }
}



