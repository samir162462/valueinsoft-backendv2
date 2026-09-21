package com.example.valueinsoftbackend.Service.company;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.Request.CreateCompanyRequest;
import com.example.valueinsoftbackend.Model.Response.BranchCreationResponse;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.Service.BusinessPackageCatalogService;
import com.example.valueinsoftbackend.Service.branch.BranchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CompanyServiceTest {
    private DbCompany dbCompany;
    private DbUsers dbUsers;
    private BranchService branchService;
    private BusinessPackageCatalogService businessPackageCatalogService;
    private CompanyService companyService;

    @BeforeEach
    void setUp() {
        dbCompany = Mockito.mock(DbCompany.class);
        dbUsers = Mockito.mock(DbUsers.class);
        branchService = Mockito.mock(BranchService.class);
        businessPackageCatalogService = Mockito.mock(BusinessPackageCatalogService.class);
        companyService = new CompanyService(dbCompany, dbUsers, branchService, businessPackageCatalogService);
    }

    @Test
    void getCompanyForOwnerUserNameTrimsUserNameAndLoadsCompanyByOwnerId() {
        User owner = user(501, "samir");
        Company company = company(1074, "ValueINSoft");
        when(dbUsers.getUser(eq("samir"))).thenReturn(owner);
        when(dbCompany.getCompanyByOwnerId(eq(501))).thenReturn(company);

        Company result = companyService.getCompanyForOwnerUserName("  samir  ");

        assertEquals(1074, result.getCompanyId());
        verify(dbUsers).getUser("samir");
        verify(dbCompany).getCompanyByOwnerId(501);
    }

    @Test
    void getCompanyForOwnerUserNameRejectsMissingUser() {
        when(dbUsers.getUser(eq("missing"))).thenReturn(null);

        ApiException exception = assertThrows(ApiException.class, () ->
                companyService.getCompanyForOwnerUserName(" missing "));

        assertEquals("USER_NOT_FOUND", exception.getCode());
    }

    @Test
    void getCompanyAndBranchesByUserNameRejectsMissingCompany() {
        when(dbCompany.getCompanyAndBranchesByUserName(eq("cashier"))).thenReturn(null);

        ApiException exception = assertThrows(ApiException.class, () ->
                companyService.getCompanyAndBranchesByUserName(" cashier "));

        assertEquals("COMPANY_NOT_FOUND", exception.getCode());
    }

    @Test
    void getCompanyByIdRejectsMissingCompany() {
        when(dbCompany.getCompanyById(eq(1074))).thenReturn(null);

        ApiException exception = assertThrows(ApiException.class, () -> companyService.getCompanyById(1074));

        assertEquals("COMPANY_NOT_FOUND", exception.getCode());
    }

    @Test
    void createCompanyCreatesTenantBootstrapsCatalogCreatesBranchAndReturnsCompany() {
        CreateCompanyRequest request = createRequest();
        User owner = user(501, "owner");
        Company created = company(1074, "ValueINSoft");
        when(dbUsers.getUserForUpdate(eq("owner"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(501))).thenReturn(false);
        when(dbCompany.createCompany(eq("ValueINSoft"), eq("pro"), eq(2500), eq(501), eq("logo.png"), eq("EGP")))
                .thenReturn(1074);
        when(dbCompany.createCompanySchema(eq(1074))).thenReturn(true);
        when(dbCompany.finalizeCompanyProvisioning(eq(1074))).thenReturn(true);
        when(businessPackageCatalogService.resolveBusinessPackageId(eq(" retail ")))
                .thenReturn("retail");
        when(branchService.createFirstBranch(1074, "Main", "Egypt", "owner"))
                .thenReturn(new BranchCreationResponse(2001, true, true, "pending_payment", "First branch provisioned"));
        when(dbCompany.getCompanyById(eq(1074))).thenReturn(created);

        Company result = companyService.createCompany(request, "owner : Client");

        assertEquals(1074, result.getCompanyId());
        verify(dbUsers).updateRole("public", 501, "Owner");
        verify(businessPackageCatalogService).bootstrapTenantForNewCompany(1074, "pro", "retail", "pro", 501);
        verify(branchService).createFirstBranch(1074, "Main", "Egypt", "owner");
        verify(businessPackageCatalogService).markTenantAwaitingPayment(1074, 2001);
        verify(dbCompany).finalizeCompanyProvisioning(1074);
    }

    @Test
    void createCompanyMapsLegacyBranchMajorWhenBusinessPackageMissing() {
        CreateCompanyRequest request = createRequest();
        request.setBusinessPackageId(" ");
        request.setBranchMajor("mobile");
        request.setBranchName("Main");
        User owner = user(501, "owner");
        when(dbUsers.getUserForUpdate(eq("owner"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(501))).thenReturn(false);
        when(dbCompany.createCompany(eq("ValueINSoft"), eq("pro"), eq(2500), eq(501), eq("logo.png"), eq("EGP")))
                .thenReturn(1074);
        when(dbCompany.createCompanySchema(eq(1074))).thenReturn(true);
        when(dbCompany.finalizeCompanyProvisioning(eq(1074))).thenReturn(true);
        when(businessPackageCatalogService.mapLegacyBranchMajorToBusinessPackage(eq("mobile"))).thenReturn("mobile-retail");
        when(branchService.createFirstBranch(1074, "Main", "Egypt", "owner"))
                .thenReturn(new BranchCreationResponse(2001, true, true, "pending_payment", "First branch provisioned"));
        when(dbCompany.getCompanyById(eq(1074))).thenReturn(company(1074, "ValueINSoft"));

        companyService.createCompany(request, "owner : Client");

        verify(businessPackageCatalogService).bootstrapTenantForNewCompany(1074, "pro", "mobile-retail", "pro", 501);
        verify(branchService).createFirstBranch(1074, "Main", "Egypt", "owner");
        verify(dbCompany).finalizeCompanyProvisioning(1074);
    }

    @Test
    void createCompanyRejectsIncompleteProvisioningBeforeLoadingCompany() {
        CreateCompanyRequest request = createRequest();
        User owner = user(501, "owner");
        when(dbUsers.getUserForUpdate(eq("owner"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(501))).thenReturn(false);
        when(dbCompany.createCompany(eq("ValueINSoft"), eq("pro"), eq(2500), eq(501), eq("logo.png"), eq("EGP")))
                .thenReturn(1074);
        when(dbCompany.createCompanySchema(eq(1074))).thenReturn(true);
        when(businessPackageCatalogService.resolveBusinessPackageId(eq(" retail "))).thenReturn("retail");
        when(branchService.createFirstBranch(1074, "Main", "Egypt", "owner"))
                .thenReturn(new BranchCreationResponse(2001, true, true, "pending_payment", "First branch provisioned"));
        when(dbCompany.finalizeCompanyProvisioning(eq(1074))).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () -> companyService.createCompany(request, "owner : Client"));

        assertEquals("COMPANY_DEFAULTS_PROVISIONING_FAILED", exception.getCode());
        verify(dbCompany, never()).getCompanyById(1074);
    }

    @Test
    void createCompanyRejectsOwnerThatAlreadyHasCompany() {
        User owner = user(501, "owner");
        when(dbUsers.getUserForUpdate(eq("owner"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(501))).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () -> companyService.createCompany(createRequest(), "owner : Client"));

        assertEquals("OWNER_ALREADY_HAS_COMPANY", exception.getCode());
        verify(dbCompany, never()).createCompany(
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.anyInt(),
                Mockito.anyInt(),
                Mockito.any(),
                Mockito.anyString()
        );
    }

    @Test
    void updateCompanyImageRejectsMissingCompany() {
        when(dbCompany.updateCompanyImage(eq(1074), eq("logo.png"))).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                companyService.updateCompanyImage(1074, "logo.png"));

        assertEquals("COMPANY_NOT_FOUND", exception.getCode());
    }

    @Test
    void updateCompanyImageAcceptsSingleUpdatedRow() {
        when(dbCompany.updateCompanyImage(eq(1074), eq("logo.png"))).thenReturn(1);

        companyService.updateCompanyImage(1074, "logo.png");

        verify(dbCompany).updateCompanyImage(1074, "logo.png");
    }

    @Test
    void anonymousExistingAccountOnboardingIsRejectedBeforeLookupOrWrites() {
        ApiException error = assertThrows(ApiException.class, () -> companyService.createCompany(createRequest(), null));
        assertEquals("OWNER_AUTHENTICATION_REQUIRED", error.getCode());
        Mockito.verifyNoInteractions(dbUsers, dbCompany, branchService, businessPackageCatalogService);
    }

    @Test
    void authenticatedUserCannotSelectAnotherOwnerByEmailOrName() {
        when(dbUsers.getUserForUpdate("attacker")).thenReturn(user(600, "attacker"));
        for (String email : new String[]{null, "victim@example.com"}) {
            CreateCompanyRequest request = createRequest();
            request.setOwnerEmail(email);
            ApiException error = assertThrows(ApiException.class, () -> companyService.createCompany(request, "attacker : Client"));
            assertEquals("OWNER_IDENTITY_MISMATCH", error.getCode());
        }
        Mockito.verifyNoInteractions(dbCompany, branchService, businessPackageCatalogService);
        verify(dbUsers, never()).getUserByUserNameOrEmail(Mockito.anyString());
    }

    @Test
    void onboardingCannotMoveAnExistingTenantMember() {
        User owner = user(501, "owner");
        owner.setBranchId(12);
        when(dbUsers.getUserForUpdate("owner")).thenReturn(owner);
        ApiException error = assertThrows(ApiException.class, () -> companyService.createCompany(createRequest(), "owner : Owner"));
        assertEquals("OWNER_ALREADY_ASSIGNED", error.getCode());
        Mockito.verifyNoInteractions(dbCompany, branchService, businessPackageCatalogService);
    }

    @Test
    void protectedRoleAssignmentAlsoPreventsMembershipTransfer() {
        when(dbUsers.getUserForUpdate("owner")).thenReturn(user(501, "owner"));
        when(dbUsers.hasActiveTenantAssignment(501)).thenReturn(true);
        ApiException error = assertThrows(ApiException.class, () -> companyService.createCompany(createRequest(), "owner : Client"));
        assertEquals("OWNER_ALREADY_ASSIGNED", error.getCode());
        Mockito.verifyNoInteractions(dbCompany, branchService, businessPackageCatalogService);
    }
    @Test
    void authenticatedUsernameIsNotTrimmedIntoAnotherIdentity() {
        User attacker = user(600, " owner ");
        attacker.setEmail("attacker@example.com");
        when(dbUsers.getUserForUpdate(" owner ")).thenReturn(attacker);
        ApiException error = assertThrows(ApiException.class,
                () -> companyService.createCompany(createRequest(), " owner  : Client"));
        assertEquals("OWNER_IDENTITY_MISMATCH", error.getCode());
        verify(dbUsers, never()).getUserForUpdate("owner");
        Mockito.verifyNoInteractions(dbCompany, branchService, businessPackageCatalogService);
    }
    private CreateCompanyRequest createRequest() {
        CreateCompanyRequest request = new CreateCompanyRequest();
        request.setCompanyName(" ValueINSoft ");
        request.setBranchName(" Main ");
        request.setPlan(" pro ");
        request.setEstablishPrice(2500);
        request.setOwnerName(" owner ");
        request.setComImg(" logo.png ");
        request.setCurrency(" EGP ");
        request.setBusinessPackageId(" retail ");
        return request;
    }

    private User user(int userId, String userName) {
        return new User(
                userId,
                userName,
                "password",
                userName + "@example.com",
                "First",
                "Last",
                "01000000000",
                "User",
                1,
                0,
                Timestamp.valueOf("2026-01-01 00:00:00")
        );
    }

    private Company company(int companyId, String companyName) {
        return new Company(
                companyId,
                companyName,
                Timestamp.valueOf("2026-01-01 00:00:00"),
                "pro",
                2500,
                "EGP",
                "logo.png",
                new ArrayList<>()
        );
    }
}
