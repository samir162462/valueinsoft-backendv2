package com.example.valueinsoftbackend.Service.platform;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbClient;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbConfigurationAdmin;
import com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminReadModels;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosProduct;
import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.ProductFilter;
import com.example.valueinsoftbackend.Service.billing.BillingSchedulerService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformAdminCompanyServiceProductLimitTest {

    @Test
    void allBranchProductDetailReadIsBoundedBeforeMerge() {
        DbCompany companies = mock(DbCompany.class);
        DbBranch branches = mock(DbBranch.class);
        DbPosProduct products = mock(DbPosProduct.class);
        PlatformAuthorizationService authorization = mock(PlatformAuthorizationService.class);
        PlatformAdminCompanyService service = new PlatformAdminCompanyService(
                mock(DbPlatformAdminReadModels.class),
                companies,
                branches,
                mock(DbConfigurationAdmin.class),
                mock(DbClient.class),
                products,
                mock(DbUsers.class),
                authorization,
                mock(BillingSchedulerService.class),
                mock(PlatformAdminAuditService.class),
                mock(PlatformSupportService.class));
        Company company = new Company(7, "Company", null, null, 0, null, null, new ArrayList<>());
        when(companies.getCompanyById(7)).thenReturn(company);
        when(branches.getBranchByCompanyId(7)).thenReturn(List.of(branch(11), branch(12)));
        when(products.getLatestProductsForPlatform(
                any(String.class), any(Integer.class), any(ProductFilter.class), any(Integer.class)))
                .thenReturn(List.of());

        service.getCompanyProductsForAuthenticatedUser("admin", 7, null, 9_999);

        verify(authorization).requirePlatformCapability("admin", "platform.company.read");
        verify(products).getLatestProductsForPlatform(
                eq("11"), eq(7), any(ProductFilter.class), eq(1000));
        verify(products).getLatestProductsForPlatform(
                eq("12"), eq(7), any(ProductFilter.class), eq(1000));
    }

    @Test
    void clientDetailReadUsesTheValidatedPlatformRepositoryLimit() {
        DbCompany companies = mock(DbCompany.class);
        DbClient clients = mock(DbClient.class);
        PlatformAuthorizationService authorization = mock(PlatformAuthorizationService.class);
        PlatformAdminCompanyService service = new PlatformAdminCompanyService(
                mock(DbPlatformAdminReadModels.class),
                companies,
                mock(DbBranch.class),
                mock(DbConfigurationAdmin.class),
                clients,
                mock(DbPosProduct.class),
                mock(DbUsers.class),
                authorization,
                mock(BillingSchedulerService.class),
                mock(PlatformAdminAuditService.class),
                mock(PlatformSupportService.class));
        when(companies.getCompanyById(7)).thenReturn(
                new Company(7, "Company", null, null, 0, null, null, new ArrayList<>()));

        service.getCompanyClientsForAuthenticatedUser("admin", 7, null, 9_999);

        verify(authorization).requirePlatformCapability("admin", "platform.company.read");
        verify(clients).getLatestClientsForPlatform(7, 1000, 0);
    }

    private Branch branch(int id) {
        return new Branch(id, 7, "Branch " + id, null, null);
    }
}
