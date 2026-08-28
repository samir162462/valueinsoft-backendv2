package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.CreateBranchRequest;
import com.example.valueinsoftbackend.Model.Response.BranchCreationResponse;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import com.example.valueinsoftbackend.Service.branch.BranchService;
import com.example.valueinsoftbackend.Service.branch.BranchSettingsService;
import com.example.valueinsoftbackend.Service.branch.BranchOnboardingService;
import com.example.valueinsoftbackend.Service.company.CompanyService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.security.Principal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BranchControllerTest {

    private static final Principal PRINCIPAL = () -> "owner@example.com";

    @Test
    void creationAuthorizesRequestCompanyBeforeProvisioning() {
        BranchService branchService = mock(BranchService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        BranchController controller = controller(branchService, authorizationService);
        CreateBranchRequest request = request(42);
        BranchCreationResponse expected = new BranchCreationResponse(
                7, true, true, "pending_payment", "Branch created successfully");
        when(branchService.createBillableBranch(request, PRINCIPAL.getName())).thenReturn(expected);

        var response = controller.createBranch(request, PRINCIPAL);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(authorizationService).assertAuthenticatedCapability(
                PRINCIPAL.getName(), 42, null, "company.settings.edit");
        verify(branchService).createBillableBranch(request, PRINCIPAL.getName());
    }

    @Test
    void foreignTenantDenialStopsCreationBeforeAnyWrite() {
        BranchService branchService = mock(BranchService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        BranchController controller = controller(branchService, authorizationService);
        CreateBranchRequest request = request(99);
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "TENANT_ACCESS_DENIED", "Tenant access denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        PRINCIPAL.getName(), 99, null, "company.settings.edit");

        ApiException exception = assertThrows(ApiException.class,
                () -> controller.createBranch(request, PRINCIPAL));

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatus());
        assertEquals("TENANT_ACCESS_DENIED", exception.getCode());
        verifyNoInteractions(branchService);
    }

    private BranchController controller(BranchService branchService,
                                        AuthorizationService authorizationService) {
        return new BranchController(
                mock(CompanyService.class),
                branchService,
                mock(SubscriptionService.class),
                authorizationService,
                mock(BranchSettingsService.class),
                mock(BranchOnboardingService.class)
        );
    }

    private CreateBranchRequest request(int companyId) {
        CreateBranchRequest request = new CreateBranchRequest();
        request.setCompanyId(companyId);
        request.setBranchName("Downtown");
        request.setBranchLocation("Cairo");
        request.setBranchMajor("Mobiles");
        request.setCreationRequestId(UUID.fromString("2c8889f8-3a30-4c6e-92c2-7f0b6df3b0b7"));
        return request;
    }
}
