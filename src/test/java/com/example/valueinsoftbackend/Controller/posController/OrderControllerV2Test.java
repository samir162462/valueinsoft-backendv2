package com.example.valueinsoftbackend.Controller.posController;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.CreateOrderRequest;
import com.example.valueinsoftbackend.Model.Request.OrderItemRequest;
import com.example.valueinsoftbackend.Model.Response.CreateOrderResult;
import com.example.valueinsoftbackend.Service.OrderHistoryService;
import com.example.valueinsoftbackend.Service.OrderService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.security.Principal;
import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The POS sale endpoint. Until now it had no test of its own.
 *
 * Two properties here are load-bearing beyond this class:
 *
 *  - **200 vs 201.** A replayed sale returns 200, a new one 201. The mobile outbox retries
 *    on reconnect using the same idempotency key, so if a replay ever started returning 201
 *    the client would have no way to distinguish "recorded twice" from "recorded once".
 *  - **The company id passed downstream is the *resolved* one**, not the path variable. The
 *    path variable is caller-supplied; using it after resolution would make the tenant guard
 *    decorative.
 *
 * Follows `InventoryOperationControllerTest`: the controller is exercised directly with a
 * lambda `Principal` rather than through MockMvc, which keeps the test about the controller's
 * own logic instead of Spring Security wiring.
 */
class OrderControllerV2Test {

    private static final int PATH_COMPANY_ID = 11;
    private static final int RESOLVED_COMPANY_ID = 11;
    private static final int BRANCH_ID = 7;

    private DbPosOrder dbPosOrder;
    private OrderService orderService;
    private OrderHistoryService orderHistoryService;
    private AuthorizationService authorizationService;
    private TenantScopeGuard tenantScopeGuard;
    private OrderController controller;

    private final Principal principal = () -> "cashier.one";

    @BeforeEach
    void setUp() {
        dbPosOrder = mock(DbPosOrder.class);
        orderService = mock(OrderService.class);
        orderHistoryService = mock(OrderHistoryService.class);
        authorizationService = mock(AuthorizationService.class);
        tenantScopeGuard = mock(TenantScopeGuard.class);
        controller = new OrderController(
                dbPosOrder, orderService, orderHistoryService, authorizationService, tenantScopeGuard);

        when(tenantScopeGuard.requireScope(anyString(), anyInt(), anyInt()))
                .thenReturn(new TenantScopeGuard.ResolvedTenantScope(RESOLVED_COMPANY_ID, BRANCH_ID));
    }

    @Test
    void returnsCreatedForANewSale() {
        CreateOrderRequest request = saleRequest();
        CreateOrderResult result = result(false);
        when(orderService.createOrder(eq(request), eq(RESOLVED_COMPANY_ID))).thenReturn(result);

        ResponseEntity<CreateOrderResult> response =
                controller.newOrderV2(request, PATH_COMPANY_ID, principal);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertSame(result, response.getBody());
    }

    @Test
    void returnsOkForAReplayedSale() {
        CreateOrderRequest request = saleRequest();
        CreateOrderResult result = result(true);
        when(orderService.createOrder(eq(request), eq(RESOLVED_COMPANY_ID))).thenReturn(result);

        ResponseEntity<CreateOrderResult> response =
                controller.newOrderV2(request, PATH_COMPANY_ID, principal);

        // The offline outbox replays on reconnect with the same key. 200 is how the client
        // learns the sale was already recorded rather than recorded again.
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(result, response.getBody());
    }

    @Test
    void requiresTheSaleCreateCapabilityOnTheRequestedBranch() {
        CreateOrderRequest request = saleRequest();
        when(orderService.createOrder(any(), anyInt())).thenReturn(result(false));

        controller.newOrderV2(request, PATH_COMPANY_ID, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                "cashier.one", RESOLVED_COMPANY_ID, BRANCH_ID, "pos.sale.create");
    }

    @Test
    void resolvesTenantScopeBeforeAuthorizing() {
        CreateOrderRequest request = saleRequest();
        when(orderService.createOrder(any(), anyInt())).thenReturn(result(false));

        controller.newOrderV2(request, PATH_COMPANY_ID, principal);

        verify(tenantScopeGuard).requireScope("cashier.one", PATH_COMPANY_ID, BRANCH_ID);
    }

    @Test
    void postsAgainstTheResolvedCompanyRatherThanThePathVariable() {
        // A caller could put any company id in the path. Everything downstream must use the
        // id the guard resolved, or the guard is decorative.
        when(tenantScopeGuard.requireScope(anyString(), anyInt(), anyInt()))
                .thenReturn(new TenantScopeGuard.ResolvedTenantScope(99, BRANCH_ID));
        CreateOrderRequest request = saleRequest();
        when(orderService.createOrder(any(), eq(99))).thenReturn(result(false));

        controller.newOrderV2(request, 4321, principal);

        verify(orderService).createOrder(request, 99);
        verify(orderService, never()).createOrder(any(), eq(4321));
    }

    @Test
    void doesNotPostWhenTheCapabilityCheckFails() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "Not permitted"))
                .when(authorizationService)
                .assertAuthenticatedCapability(anyString(), anyInt(), anyInt(), anyString());

        ApiException error = assertThrows(ApiException.class,
                () -> controller.newOrderV2(saleRequest(), PATH_COMPANY_ID, principal));

        assertEquals("CAPABILITY_DENIED", error.getCode());
        verify(orderService, never()).createOrder(any(), anyInt());
    }

    @Test
    void doesNotAuthorizeOrPostWhenTenantScopeIsRejected() {
        when(tenantScopeGuard.requireScope(anyString(), anyInt(), anyInt()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "TENANT_SCOPE_DENIED", "Wrong tenant"));

        ApiException error = assertThrows(ApiException.class,
                () -> controller.newOrderV2(saleRequest(), PATH_COMPANY_ID, principal));

        assertEquals("TENANT_SCOPE_DENIED", error.getCode());
        // Scope failure must short-circuit everything; authorizing against an unresolved
        // tenant would be asking the wrong question.
        verify(authorizationService, never())
                .assertAuthenticatedCapability(anyString(), anyInt(), anyInt(), anyString());
        verify(orderService, never()).createOrder(any(), anyInt());
    }

    @Test
    void propagatesAShiftConflictUnchanged() {
        // The offline client branches on this code to tell the cashier the sale belongs to a
        // shift that is no longer open. It must reach them intact.
        when(orderService.createOrder(any(), anyInt()))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "POS_SHIFT_MISMATCH",
                        "This sale belongs to shift 42, but shift 43 is currently open"));

        ApiException error = assertThrows(ApiException.class,
                () -> controller.newOrderV2(saleRequest(), PATH_COMPANY_ID, principal));

        assertEquals("POS_SHIFT_MISMATCH", error.getCode());
        assertEquals(HttpStatus.CONFLICT, error.getStatus());
    }

    private CreateOrderRequest saleRequest() {
        return new CreateOrderRequest(
                0, null, "Walk-in", "Dirict", 0, 100, "cashier.one", BRANCH_ID, 0, 100,
                // (itemId, itemName, quantity, price, total, productId, productUnitIds,
                //  unitIdentifiers, serial) — serial is last, after both lists.
                List.of(new OrderItemRequest(1, "Item", 1, 100, 100, 1, List.of(), List.of(), "")),
                null, null, null, null, null, "CLIENT", 0, null,
                "idem-key-1", null);
    }

    private CreateOrderResult result(boolean idempotencyHit) {
        return new CreateOrderResult(
                501, "R-501", idempotencyHit, 42, Timestamp.valueOf("2026-08-28 10:00:00"));
    }
}
