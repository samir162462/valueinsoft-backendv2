package com.example.valueinsoftbackend.Controller.posController;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.Response.OrderHeaderPageResponse;
import com.example.valueinsoftbackend.Service.OrderHistoryService;
import com.example.valueinsoftbackend.Service.OrderService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import jakarta.validation.constraints.Max;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.security.Principal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderHistoryV2ControllerTest {

    @Test
    void periodHistoryUsesResolvedTenantAndReadCapability() {
        DbPosOrder repository = mock(DbPosOrder.class);
        OrderService orderService = mock(OrderService.class);
        OrderHistoryService history = mock(OrderHistoryService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        TenantScopeGuard scopeGuard = mock(TenantScopeGuard.class);
        OrderController controller = new OrderController(
                repository, orderService, history, authorization, scopeGuard);
        Principal principal = () -> "cashier@example.com";
        LocalDateTime from = LocalDateTime.of(2026, 8, 1, 0, 0);
        LocalDateTime to = from.plusDays(1);
        OrderHeaderPageResponse expected =
                new OrderHeaderPageResponse(List.of(), null, false, 50);
        when(scopeGuard.requireScope("cashier@example.com", 7, 11))
                .thenReturn(new TenantScopeGuard.ResolvedTenantScope(7, 11));
        when(history.byPeriod(7, 11, from, to, null, 50)).thenReturn(expected);

        OrderHeaderPageResponse actual = controller.orderHeadersByPeriod(
                7, 11, from, to, null, 50, principal);

        assertEquals(expected, actual);
        verify(authorization).assertAuthenticatedCapability(
                "cashier@example.com", 7, 11, "pos.sale.read");
        verify(history).byPeriod(7, 11, from, to, null, 50);
    }

    @Test
    void endpointContractCapsRequestedSizeAtTwoHundred() throws Exception {
        Method method = OrderController.class.getMethod(
                "orderHeadersByPeriod",
                int.class,
                int.class,
                LocalDateTime.class,
                LocalDateTime.class,
                Integer.class,
                Integer.class,
                Principal.class);

        Max max = method.getParameters()[5].getAnnotation(Max.class);

        assertEquals(200, max.value());
    }

    @Test
    void legacyClientHistoryAdvertisesV2SuccessorAndSunset() {
        DbPosOrder repository = mock(DbPosOrder.class);
        OrderService orderService = mock(OrderService.class);
        OrderHistoryService history = mock(OrderHistoryService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        TenantScopeGuard scopeGuard = mock(TenantScopeGuard.class);
        OrderController controller = new OrderController(
                repository, orderService, history, authorization, scopeGuard);
        Principal principal = () -> "cashier@example.com";
        ArrayList<Order> expected = new ArrayList<>();
        when(scopeGuard.requireScope("cashier@example.com", 7, 11))
                .thenReturn(new TenantScopeGuard.ResolvedTenantScope(7, 11));
        when(repository.getOrdersByClientId(19, 11, 7)).thenReturn(expected);

        var response = controller.getOrdersByClientId(19, 11, 7, principal);

        assertEquals(expected, response.getBody());
        assertEquals("true", response.getHeaders().getFirst("Deprecation"));
        assertEquals("Wed, 30 Sep 2026 23:59:59 GMT", response.getHeaders().getFirst("Sunset"));
        assertEquals("</Order/v2/pos/7/clients/19/orders?branchId=11>; rel=\"successor-version\"",
                response.getHeaders().getFirst("Link"));
    }
}
