package com.example.valueinsoftbackend.Service.company;

import com.example.valueinsoftbackend.Service.BusinessPackageCatalogService;
import com.example.valueinsoftbackend.Service.branch.BranchService;
import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.Request.CreateCompanyRequest;
import com.example.valueinsoftbackend.Model.Response.BranchCreationResponse;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.Config.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
public class CompanyService {

    private final DbCompany dbCompany;
    private final DbUsers dbUsers;
    private final BranchService branchService;
    private final BusinessPackageCatalogService businessPackageCatalogService;

    public CompanyService(DbCompany dbCompany,
                          DbUsers dbUsers,
                          BranchService branchService,
                          BusinessPackageCatalogService businessPackageCatalogService) {
        this.dbCompany = dbCompany;
        this.dbUsers = dbUsers;
        this.branchService = branchService;
        this.businessPackageCatalogService = businessPackageCatalogService;
    }

    @Cacheable(cacheNames = CacheConfig.COMPANY_BY_OWNER, key = "#userName")
    public Company getCompanyForOwnerUserName(String userName) {
        User user = dbUsers.getUser(normalize(userName));
        if (user == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found");
        }
        return dbCompany.getCompanyByOwnerId(user.getUserId());
    }

    @Cacheable(cacheNames = CacheConfig.COMPANY_BRANCHES_BY_USER, key = "#userName")
    public Company getCompanyAndBranchesByUserName(String userName) {
        Company company = dbCompany.getCompanyAndBranchesByUserName(normalize(userName));
        if (company == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND", "Company not found");
        }
        return company;
    }

    @Cacheable(cacheNames = CacheConfig.COMPANY_BY_ID, key = "#companyId")
    public Company getCompanyById(int companyId) {
        Company company = dbCompany.getCompanyById(companyId);
        if (company == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND", "Company not found");
        }
        return company;
    }

    public java.util.ArrayList<Company> getAllCompanies() {
        return dbCompany.getAllCompanies();
    }

    @Transactional
    @CacheEvict(cacheNames = {
            CacheConfig.COMPANY_BY_OWNER,
            CacheConfig.COMPANY_BRANCHES_BY_USER,
            CacheConfig.COMPANY_BY_ID,
            CacheConfig.BRANCHES_BY_COMPANY,
            CacheConfig.BRANCH_BY_ID,
            CacheConfig.CATEGORY_JSON_FLAT,
            CacheConfig.CATEGORY_PAIRS,
            CacheConfig.MAIN_MAJORS
    }, allEntries = true)
    public Company createCompany(CreateCompanyRequest request, String authenticatedName) {
        User owner = resolveOrCreateOwner(request, authenticatedName);
        if (owner == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "OWNER_NOT_FOUND", "Owner user not found");
        }

        if (dbCompany.ownerHasCompany(owner.getUserId())) {
            throw new ApiException(HttpStatus.CONFLICT, "OWNER_ALREADY_HAS_COMPANY", "The Owner already has Company!");
        }

        int companyId = dbCompany.createCompany(
                normalize(request.getCompanyName()),
                normalize(request.getPlan()),
                request.getEstablishPrice(),
                owner.getUserId(),
                normalizeNullable(request.getComImg()),
                normalize(request.getCurrency())
        );
        if (companyId <= 0) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "COMPANY_CREATE_FAILED", "Company could not be created");
        }

        if (!dbCompany.createCompanySchema(companyId)) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "COMPANY_SCHEMA_CREATION_FAILED",
                    "Company schema provisioning failed"
            );
        }

        dbUsers.updateRole("public", owner.getUserId(), "Owner");
        businessPackageCatalogService.bootstrapTenantForNewCompany(
                companyId,
                normalize(request.getPlan()),
                resolveBusinessPackageId(request),
                normalize(request.getPlan()),
                owner.getUserId()
        );

        String branchName = normalize(request.getBranchName());
        if (branchName.length() <= 2) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BRANCH_NAME_INVALID", "Branch name must contain at least 3 characters");
        }
        BranchCreationResponse firstBranch = branchService.createFirstBranch(
                companyId,
                branchName,
                "Egypt",
                owner.getUserName()
        );
        dbUsers.updateUserBranch(owner.getUserName(), firstBranch.branchId());

        if (!dbCompany.finalizeCompanyProvisioning(companyId)) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "COMPANY_DEFAULTS_PROVISIONING_FAILED",
                    "Company defaults provisioning failed"
            );
        }

        if (firstBranch.billingRequired()) {
            businessPackageCatalogService.markTenantAwaitingPayment(companyId, firstBranch.branchId());
        } else {
            businessPackageCatalogService.completeTenantOnboardingAfterBilling(companyId, firstBranch.branchId());
        }

        Company company = dbCompany.getCompanyById(companyId);
        if (company == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "COMPANY_LOAD_FAILED", "Company was created but could not be loaded");
        }

        log.info("Created company {} for owner {}", companyId, owner.getUserName());
        return company;
    }

    @Transactional
    @CacheEvict(cacheNames = {
            CacheConfig.COMPANY_BY_OWNER,
            CacheConfig.COMPANY_BRANCHES_BY_USER,
            CacheConfig.COMPANY_BY_ID
    }, allEntries = true)
    public void updateCompanyImage(int companyId, String imgFile) {
        int rows = dbCompany.updateCompanyImage(companyId, imgFile);
        if (rows != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND", "Company not found");
        }
        log.info("Updated image for company {}", companyId);
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private String normalizeNullable(String value) {
        return value == null ? null : value.trim();
    }

    private User resolveOrCreateOwner(CreateCompanyRequest request, String authenticatedName) {
        CreateCompanyRequest.OwnerUserRequest ownerUser = request.getOwnerUser();
        if (ownerUser != null) {
            String userName = normalize(ownerUser.getUserName());
            String email = normalize(ownerUser.getEmail());
            if (dbUsers.checkExistUsername(userName)) {
                throw new ApiException(HttpStatus.CONFLICT, "OWNER_USERNAME_EXISTS", "The owner username already exists");
            }
            if (dbUsers.checkExistingEmail(email)) {
                throw new ApiException(HttpStatus.CONFLICT, "OWNER_EMAIL_EXISTS", "The owner email already exists");
            }
            dbUsers.addUser(
                    userName,
                    ownerUser.getPassword(),
                    email,
                    "Owner",
                    normalize(ownerUser.getFirstName()),
                    normalize(ownerUser.getLastName()),
                    ownerUser.getGender(),
                    normalize(ownerUser.getPhone()),
                    0,
                    null
            );
            return dbUsers.getUser(userName);
        }

        if (authenticatedName == null || authenticatedName.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "OWNER_AUTHENTICATION_REQUIRED",
                    "Sign in before creating a company for an existing account");
        }
        String userName = authenticatedName.split(" : ", 2)[0];
        // Serialize duplicate onboarding attempts on the authenticated account row.
        User owner = dbUsers.getUserForUpdate(userName);
        if (owner == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "OWNER_AUTHENTICATION_REQUIRED", "Authenticated account not found");
        }
        String email = normalize(request.getOwnerEmail());
        boolean matches = email.isEmpty()
                ? normalize(request.getOwnerName()).equals(owner.getUserName())
                : email.equalsIgnoreCase(owner.getEmail());
        if (!matches) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_IDENTITY_MISMATCH",
                    "Company owner must be the authenticated account");
        }
        if (owner.getBranchId() > 0 || dbUsers.hasActiveTenantAssignment(owner.getUserId())) {
            throw new ApiException(HttpStatus.CONFLICT, "OWNER_ALREADY_ASSIGNED",
                    "Existing tenant membership requires an authorized transfer workflow");
        }
        return owner;
    }

    private String resolveBusinessPackageId(CreateCompanyRequest request) {
        if (request == null) {
            return businessPackageCatalogService.resolveBusinessPackageId(null);
        }

        if (request.getBusinessPackageId() != null && !request.getBusinessPackageId().trim().isEmpty()) {
            return businessPackageCatalogService.resolveBusinessPackageId(request.getBusinessPackageId());
        }

        return businessPackageCatalogService.mapLegacyBranchMajorToBusinessPackage(request.getBranchMajor());
    }
}
