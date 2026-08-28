package com.example.valueinsoftbackend.Service.branch;

import com.example.valueinsoftbackend.Service.BusinessPackageCatalogService;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import com.example.valueinsoftbackend.Service.finance.FinanceDefaultAccountsService;
import com.example.valueinsoftbackend.Service.HRService;
import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Request.CreateBranchRequest;
import com.example.valueinsoftbackend.Model.Response.BranchCreationResponse;
import com.example.valueinsoftbackend.Config.CacheConfig;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.UUID;

@Service
@Slf4j
public class BranchService {

    private final DbBranch dbBranch;
    private final BusinessPackageCatalogService businessPackageCatalogService;
    private final FinanceDefaultAccountsService financeDefaultAccountsService;
    private final SubscriptionService subscriptionService;
    private final HRService hrService;

    public BranchService(DbBranch dbBranch,
                         BusinessPackageCatalogService businessPackageCatalogService,
                         FinanceDefaultAccountsService financeDefaultAccountsService,
                         SubscriptionService subscriptionService,
                         HRService hrService) {
        this.dbBranch = dbBranch;
        this.businessPackageCatalogService = businessPackageCatalogService;
        this.financeDefaultAccountsService = financeDefaultAccountsService;
        this.subscriptionService = subscriptionService;
        this.hrService = hrService;
    }

    @Transactional
    @CacheEvict(cacheNames = {
            CacheConfig.BRANCHES_BY_COMPANY,
            CacheConfig.BRANCH_BY_ID,
            CacheConfig.COMPANY_BRANCHES_BY_USER,
            CacheConfig.CATEGORY_JSON_FLAT,
            CacheConfig.CATEGORY_PAIRS
    }, allEntries = true)
    public int createBranch(CreateBranchRequest request) {
        return createBranch(request.getCompanyId(), request.getBranchName(), request.getBranchLocation());
    }

    @Transactional
    @CacheEvict(cacheNames = {
            CacheConfig.BRANCHES_BY_COMPANY,
            CacheConfig.BRANCH_BY_ID,
            CacheConfig.COMPANY_BRANCHES_BY_USER,
            CacheConfig.CATEGORY_JSON_FLAT,
            CacheConfig.CATEGORY_PAIRS
    }, allEntries = true)
    public BranchCreationResponse createBillableBranch(CreateBranchRequest request, String actorUserName) {
        TenantSqlIdentifiers.requirePositive(request.getCompanyId(), "companyId");
        String branchName = normalize(request.getBranchName());
        String branchLocation = normalize(request.getBranchLocation());
        String branchMajor = businessPackageCatalogService.resolveTenantBranchMajor(request.getCompanyId());

        DbBranch.BranchCreation creation = dbBranch.createBranchWithTables(
                branchName,
                branchLocation,
                branchMajor,
                request.getCompanyId(),
                request.getCreationRequestId()
        );
        provisionBranchDefaults(request.getCompanyId(), creation.branchId());
        SubscriptionService.BranchBillingProvisioning billing =
                subscriptionService.ensurePendingBranchSubscription(creation.branchId(), actorUserName);

        log.info(
                "{} billable branch {} for company {} with billing status {}",
                creation.created() ? "Created" : "Replayed",
                creation.branchId(),
                request.getCompanyId(),
                billing.status()
        );
        return new BranchCreationResponse(
                creation.branchId(),
                creation.created(),
                billing.paymentRequired(),
                billing.status(),
                creation.created() ? "Branch created successfully" : "Branch creation request already completed"
        );
    }

    @Transactional
    @CacheEvict(cacheNames = {
            CacheConfig.BRANCHES_BY_COMPANY,
            CacheConfig.BRANCH_BY_ID,
            CacheConfig.COMPANY_BRANCHES_BY_USER,
            CacheConfig.CATEGORY_JSON_FLAT,
            CacheConfig.CATEGORY_PAIRS
    }, allEntries = true)
    public int createBranch(int companyId, String branchName, String branchLocation) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String branchMajor = businessPackageCatalogService.resolveTenantBranchMajor(companyId);
        DbBranch.BranchCreation creation = dbBranch.createBranchWithTables(
                normalize(branchName),
                normalize(branchLocation),
                branchMajor,
                companyId,
                UUID.randomUUID()
        );
        int branchId = creation.branchId();
        provisionBranchDefaults(companyId, branchId);
        log.info("Created branch {} for company {}", branchId, companyId);
        return branchId;
    }

    @Transactional
    @CacheEvict(cacheNames = {
            CacheConfig.BRANCHES_BY_COMPANY,
            CacheConfig.BRANCH_BY_ID,
            CacheConfig.COMPANY_BRANCHES_BY_USER,
            CacheConfig.CATEGORY_JSON_FLAT,
            CacheConfig.CATEGORY_PAIRS
    }, allEntries = true)
    public BranchCreationResponse createFirstBranch(int companyId,
                                                    String branchName,
                                                    String branchLocation,
                                                    String actorUserName) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String branchMajor = businessPackageCatalogService.resolveTenantBranchMajor(companyId);
        DbBranch.BranchCreation creation = dbBranch.createBranchWithTables(
                normalize(branchName),
                normalize(branchLocation),
                branchMajor,
                companyId,
                UUID.randomUUID()
        );
        provisionBranchDefaults(companyId, creation.branchId());
        SubscriptionService.BranchBillingProvisioning billing =
                subscriptionService.ensurePendingBranchSubscription(creation.branchId(), actorUserName);
        return new BranchCreationResponse(
                creation.branchId(),
                creation.created(),
                billing.paymentRequired(),
                billing.status(),
                "First branch provisioned"
        );
    }

    @Cacheable(cacheNames = CacheConfig.BRANCHES_BY_COMPANY, key = "#companyId")
    public ArrayList<Branch> getBranchesByCompanyId(int companyId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        return new ArrayList<>(dbBranch.getBranchByCompanyId(companyId));
    }

    @Cacheable(cacheNames = CacheConfig.BRANCH_BY_ID, key = "#branchId")
    public Branch getBranchById(int branchId) {
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        return dbBranch.getBranchById(branchId);
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    private void provisionBranchDefaults(int companyId, int branchId) {
        businessPackageCatalogService.provisionBranchCategoriesIfMissing(companyId, branchId);
        financeDefaultAccountsService.provisionDefaultAccountsIfMissing(companyId, branchId);
        hrService.ensureBranchWorkspace(companyId, branchId, "branch-bootstrap");
    }
}
