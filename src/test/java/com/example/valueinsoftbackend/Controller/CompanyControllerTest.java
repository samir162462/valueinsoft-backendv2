package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Service.company.CompanyService;
import com.example.valueinsoftbackend.Service.platform.PlatformAuthorizationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;

import java.security.Principal;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CompanyControllerTest {

    @Test
    @SuppressWarnings("removal")
    void legacyCompanyListRequiresPlatformCompanyRead() {
        CompanyService companyService = mock(CompanyService.class);
        PlatformAuthorizationService platformAuthorization = mock(PlatformAuthorizationService.class);
        CompanyController controller = new CompanyController(
                companyService,
                mock(AuthorizationService.class),
                platformAuthorization
        );
        Principal principal = () -> "platform-admin@example.com";
        var companies = new ArrayList<com.example.valueinsoftbackend.Model.Company>();
        when(companyService.getAllCompanies()).thenReturn(companies);

        var response = controller.getAllCompanies(principal);

        assertSame(companies, response);
        verify(platformAuthorization).requirePlatformCapability(
                principal.getName(), "platform.company.read");
        verify(companyService).getAllCompanies();
    }
}
