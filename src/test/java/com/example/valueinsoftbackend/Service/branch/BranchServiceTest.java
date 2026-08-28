package com.example.valueinsoftbackend.Service.branch;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Request.CreateBranchRequest;
import com.example.valueinsoftbackend.Service.BusinessPackageCatalogService;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import com.example.valueinsoftbackend.Service.finance.FinanceDefaultAccountsService;
import com.example.valueinsoftbackend.Service.HRService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BranchServiceTest {
    private DbBranch dbBranch;
    private BusinessPackageCatalogService businessPackageCatalogService;
    private FinanceDefaultAccountsService financeDefaultAccountsService;
    private SubscriptionService subscriptionService;
    private HRService hrService;
    private BranchService branchService;

    @BeforeEach
    void setUp() {
        dbBranch = Mockito.mock(DbBranch.class);
        businessPackageCatalogService = Mockito.mock(BusinessPackageCatalogService.class);
        financeDefaultAccountsService = Mockito.mock(FinanceDefaultAccountsService.class);
        subscriptionService = Mockito.mock(SubscriptionService.class);
        hrService = Mockito.mock(HRService.class);
        branchService = new BranchService(
                dbBranch,
                businessPackageCatalogService,
                financeDefaultAccountsService,
                subscriptionService,
                hrService
        );
        when(businessPackageCatalogService.resolveTenantBranchMajor(1074)).thenReturn("Car workshop");
    }

    @Test
    void createBranchTrimsInputCreatesBranchAndProvisionsCatalog() {
        when(dbBranch.createBranchWithTables(eq("Downtown"), eq("Cairo"), eq("Car workshop"), eq(1074), any(UUID.class)))
                .thenReturn(new DbBranch.BranchCreation(1095, true));

        int branchId = branchService.createBranch(1074, "  Downtown  ", " Cairo ");

        assertEquals(1095, branchId);
        verify(dbBranch).createBranchWithTables(eq("Downtown"), eq("Cairo"), eq("Car workshop"), eq(1074), any(UUID.class));
        verify(businessPackageCatalogService).provisionBranchCategoriesIfMissing(1074, 1095);
        verify(financeDefaultAccountsService).provisionDefaultAccountsIfMissing(1074, 1095);
        verify(hrService).ensureBranchWorkspace(1074, 1095, "branch-bootstrap");
    }

    @Test
    void createBranchRequestDelegatesToCreateBranchFields() {
        CreateBranchRequest request = new CreateBranchRequest();
        request.setCompanyId(1074);
        request.setBranchName(" Main ");
        request.setBranchLocation(" Giza ");
        when(dbBranch.createBranchWithTables(eq("Main"), eq("Giza"), eq("Car workshop"), eq(1074), any(UUID.class)))
                .thenReturn(new DbBranch.BranchCreation(2001, true));

        int branchId = branchService.createBranch(request);

        assertEquals(2001, branchId);
        verify(dbBranch).createBranchWithTables(eq("Main"), eq("Giza"), eq("Car workshop"), eq(1074), any(UUID.class));
        verify(businessPackageCatalogService).provisionBranchCategoriesIfMissing(1074, 2001);
        verify(financeDefaultAccountsService).provisionDefaultAccountsIfMissing(1074, 2001);
        verify(hrService).ensureBranchWorkspace(1074, 2001, "branch-bootstrap");
    }

    @Test
    void createBillableBranchIsIdempotentAndReturnsBillingState() {
        UUID requestId = UUID.fromString("2c8889f8-3a30-4c6e-92c2-7f0b6df3b0b7");
        CreateBranchRequest request = new CreateBranchRequest();
        request.setCompanyId(1074);
        request.setBranchName(" Downtown ");
        request.setBranchLocation(" Cairo ");
        request.setBranchMajor("Mobiles");
        request.setCreationRequestId(requestId);

        when(dbBranch.createBranchWithTables("Downtown", "Cairo", "Car workshop", 1074, requestId))
                .thenReturn(new DbBranch.BranchCreation(2001, false));
        when(subscriptionService.ensurePendingBranchSubscription(2001, "owner@example.com"))
                .thenReturn(new SubscriptionService.BranchBillingProvisioning(810L, true, "pending_payment"));

        var result = branchService.createBillableBranch(request, "owner@example.com");

        assertEquals(2001, result.branchId());
        assertEquals(false, result.created());
        assertEquals(true, result.billingRequired());
        assertEquals("pending_payment", result.status());
        verify(businessPackageCatalogService).provisionBranchCategoriesIfMissing(1074, 2001);
        verify(financeDefaultAccountsService).provisionDefaultAccountsIfMissing(1074, 2001);
        verify(hrService).ensureBranchWorkspace(1074, 2001, "branch-bootstrap");
        verify(subscriptionService).ensurePendingBranchSubscription(2001, "owner@example.com");
    }

    @Test
    void createBranchRejectsInvalidCompanyIdBeforeRepositoryCall() {
        assertThrows(IllegalArgumentException.class, () -> branchService.createBranch(0, "Main", "Giza"));

        verifyNoInteractions(dbBranch, businessPackageCatalogService, financeDefaultAccountsService, hrService);
    }

    @Test
    void getBranchesByCompanyIdReturnsRepositoryBranchesAsArrayList() {
        Branch branch = new Branch(1095, 1074, "Main", "Giza", Timestamp.valueOf("2026-06-01 10:00:00"));
        when(dbBranch.getBranchByCompanyId(eq(1074))).thenReturn(List.of(branch));

        var result = branchService.getBranchesByCompanyId(1074);

        assertEquals(1, result.size());
        assertEquals(1095, result.get(0).getBranchID());
        assertEquals("Main", result.get(0).getBranchName());
    }

    @Test
    void getBranchByIdDelegatesToRepository() {
        Branch branch = new Branch(1095, 1074, "Main", "Giza", Timestamp.valueOf("2026-06-01 10:00:00"));
        when(dbBranch.getBranchById(eq(1095))).thenReturn(branch);

        Branch result = branchService.getBranchById(1095);

        assertEquals(1095, result.getBranchID());
        assertEquals(1074, result.getBranchOfCompanyId());
    }
}
