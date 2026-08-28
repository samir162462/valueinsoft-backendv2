package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.Response.SupplierReturnsPageResponse;
import com.example.valueinsoftbackend.Model.Response.SupplierSalesPageResponse;
import com.example.valueinsoftbackend.Service.SupplierService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.security.Principal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SupplierControllerV2HistoryTest {

    @Test
    void salesPageAuthorizesBranchAndDelegatesCursor() {
        SupplierService service = mock(SupplierService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        SupplierController controller = new SupplierController(
                service, authorization, mock(TenantScopeGuard.class));
        Instant before = Instant.parse("2026-08-19T08:00:00Z");
        SupplierSalesPageResponse expected =
                new SupplierSalesPageResponse(List.of(), null, null, false, 50);
        when(service.getSupplierSalesPage(7, 11, 22, before, 500, 50))
                .thenReturn(expected);
        Principal principal = () -> "owner";

        SupplierSalesPageResponse actual = controller.getSupplierSalesPage(
                22, 7, 11, before, 500, 50, principal);

        assertSame(expected, actual);
        verify(authorization).assertAuthenticatedCapability(
                "owner", 7, 11, "suppliers.account.read");
        verify(service).getSupplierSalesPage(7, 11, 22, before, 500, 50);
    }

    @Test
    void returnsPageUsesTheSameAuthorizationContract() {
        SupplierService service = mock(SupplierService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        SupplierController controller = new SupplierController(
                service, authorization, mock(TenantScopeGuard.class));
        SupplierReturnsPageResponse expected =
                new SupplierReturnsPageResponse(List.of(), null, null, false, 50);
        when(service.getSupplierReturnsPage(7, 11, 22, null, null, null))
                .thenReturn(expected);
        Principal principal = () -> "owner";

        SupplierReturnsPageResponse actual = controller.getSupplierReturnsPage(
                22, 7, 11, null, null, null, principal);

        assertSame(expected, actual);
        verify(authorization).assertAuthenticatedCapability(
                "owner", 7, 11, "suppliers.account.read");
        verify(service).getSupplierReturnsPage(7, 11, 22, null, null, null);
    }

    @Test
    @SuppressWarnings("removal")
    void legacySalesRouteAdvertisesItsBoundedSuccessor() {
        SupplierService service = mock(SupplierService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        SupplierController controller = new SupplierController(
                service, authorization, mock(TenantScopeGuard.class));
        when(service.getSupplierSales(7, 11, 22)).thenReturn(List.of());

        ResponseEntity<?> response = controller.getSupplierSales(
                22, 7, 11, () -> "owner");

        assertEquals("true", response.getHeaders().getFirst("Deprecation"));
        assertEquals("Wed, 30 Sep 2026 23:59:59 GMT",
                response.getHeaders().getFirst("Sunset"));
        assertEquals("</suppliers/v2/7/11/22/sales?size=200>; rel=\"successor-version\"",
                response.getHeaders().getFirst("Link"));
        verify(authorization).assertAuthenticatedCapability(
                "owner", 7, 11, "suppliers.account.read");
    }
}
