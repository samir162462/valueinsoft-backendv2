package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Inventory.InventoryReconciliationSnapshot;
import com.example.valueinsoftbackend.Service.inventory.InventoryReconciliationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.security.Principal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A thin endpoint, deliberately tested thinly. Only three things here are not restatements of the
 * code: the capability runs before the read, the {@code limit} actually reaches the query, and the
 * tenant arrives as path variables rather than the query parameters every other inventory endpoint
 * uses — a difference that matters the next time someone copies one of these controllers.
 */
class InventoryReconciliationControllerTest {

    private static final String CALLER = "mona";
    private static final int COMPANY_ID = 9;
    private static final int BRANCH_ID = 2;

    private InventoryReconciliationService reconciliationService;
    private AuthorizationService authorizationService;
    private InventoryReconciliationController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        reconciliationService = Mockito.mock(InventoryReconciliationService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        controller = new InventoryReconciliationController(reconciliationService, authorizationService);
    }

    @Test
    void theSnapshotIsGatedOnItemRead() {
        controller.snapshot(COMPANY_ID, BRANCH_ID, 200, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.read");
    }

    @Test
    void theTenantComesFromThePathAndIsCheckedAsGiven() {
        // Unusual in this codebase: companyId and branchId are @PathVariable here, not
        // @RequestParam. The capability check receives them directly, and its own tenant
        // resolution is what refuses a company or branch the caller does not belong to.
        controller.snapshot(41, 88, 200, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, 41, 88, "inventory.item.read");
        verify(reconciliationService).snapshot(41, 88, 200);
    }

    @Test
    void theRowLimitReachesTheQuery() {
        // The @Max(1000) lives in bean validation, which does not run at this layer and does not
        // run at all for an internal caller. Whatever arrives is what the query gets, so dropping
        // the argument would turn a bounded reconciliation into a full table scan.
        controller.snapshot(COMPANY_ID, BRANCH_ID, 750, principal);

        verify(reconciliationService).snapshot(COMPANY_ID, BRANCH_ID, 750);
    }

    @Test
    void aDeniedCallerReadsNothing() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        anyString(), anyInt(), anyInt(), anyString());

        assertThrows(ApiException.class, () -> controller.snapshot(COMPANY_ID, BRANCH_ID, 200, principal));

        Mockito.verifyNoInteractions(reconciliationService);
    }

    @Test
    void theCheckPrecedesTheRead() {
        InOrder order = inOrder(authorizationService, reconciliationService);

        controller.snapshot(COMPANY_ID, BRANCH_ID, 200, principal);

        order.verify(authorizationService).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
        order.verify(reconciliationService).snapshot(anyInt(), anyInt(), anyInt());
    }

    @Test
    void theSnapshotIsReturnedUnchanged() {
        // Built rather than mocked: the snapshot is a record, so a mock would depend on the
        // inline mock maker being active. The real thing costs nothing here.
        InventoryReconciliationSnapshot snapshot = new InventoryReconciliationSnapshot(
                COMPANY_ID, BRANCH_ID, Instant.parse("2026-03-01T00:00:00Z"), "OK",
                List.of(), null, List.of(), false);
        when(reconciliationService.snapshot(COMPANY_ID, BRANCH_ID, 200)).thenReturn(snapshot);

        assertSame(snapshot, controller.snapshot(COMPANY_ID, BRANCH_ID, 200, principal));
    }
}
