package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.Inventory.InventoryDamageRequest;
import com.example.valueinsoftbackend.Model.Request.Inventory.InventoryDamageReversalRequest;
import com.example.valueinsoftbackend.Model.Response.Inventory.InventoryDamageResponse;
import com.example.valueinsoftbackend.Service.inventory.InventoryDamageService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Writing stock off as damaged, and taking that write-off back.
 *
 * <p>Two things here are worth a test rather than a glance.
 *
 * <p><b>Damage borrows the adjustment capabilities.</b> There is no {@code inventory.damage.*}
 * family: recording damage asks for {@code inventory.adjustment.create} and reversing it for
 * {@code inventory.adjustment.edit}. That is a real decision with a consequence — anyone who can
 * adjust stock can write it off — and it is pinned here so that the coupling is visible rather
 * than inferred from two string literals.
 *
 * <p><b>A replay answers 200, a first write answers 201.</b> Both endpoints key off
 * {@code response.idempotentReplay()}. This is the correct shape for an idempotent command: the
 * retry gets the same body, and the status code is what tells the caller whether their request was
 * the one that did the work. Getting it backwards would be invisible in the payload.
 */
class InventoryDamageControllerTest {

    private static final String CALLER = "tarek";
    private static final int COMPANY_ID = 5;
    private static final int BRANCH_ID = 4;
    private static final long DAMAGE_ID = 3300L;

    private InventoryDamageService damageService;
    private AuthorizationService authorizationService;
    private InventoryDamageController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        damageService = Mockito.mock(InventoryDamageService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        controller = new InventoryDamageController(damageService, authorizationService);

        when(damageService.create(anyString(), any())).thenReturn(response(false));
        when(damageService.reverse(anyString(), any())).thenReturn(response(false));
    }

    // ---------------------------------------------------------------------
    // Capabilities
    // ---------------------------------------------------------------------

    @Test
    void recordingDamageUsesTheAdjustmentCreateCapability() {
        controller.create(damageRequest(), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.adjustment.create");
    }

    @Test
    void reversingDamageUsesAdjustmentEditRatherThanCreate() {
        // Reversing edits an existing write-off; it does not create a new adjustment from
        // nothing. The distinction matters because a clerk permitted to record damage is not
        // thereby permitted to undo one — undoing is how a shortage gets covered up.
        controller.reverse(DAMAGE_ID, reversalRequest(DAMAGE_ID), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.adjustment.edit");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), eq("inventory.adjustment.create"));
    }

    @Test
    void theTenantFromTheBodyIsWhatGetsChecked() {
        // No TenantScopeGuard, as with the receipt endpoint — and safe for the same reason: the
        // capability check resolves the tenant context first and refuses a company or branch the
        // principal does not belong to. The same values then reach the service, so the check and
        // the write cannot disagree.
        InventoryDamageRequest request = new InventoryDamageRequest(
                41, 88, 10L, 2, 1L, "water damage", "tarek", 0, "idem-damage-1");

        controller.create(request, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, 41, 88, "inventory.adjustment.create");
        verify(damageService).create(CALLER, request);
    }

    @Test
    void aDeniedCapabilityWritesNothingOff() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        anyString(), anyInt(), anyInt(), anyString());

        assertThrows(ApiException.class, () -> controller.create(damageRequest(), principal));

        Mockito.verifyNoInteractions(damageService);
    }

    @Test
    void theCheckPrecedesTheWrite() {
        InOrder order = inOrder(authorizationService, damageService);

        controller.create(damageRequest(), principal);

        order.verify(authorizationService).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
        order.verify(damageService).create(anyString(), any());
    }

    // ---------------------------------------------------------------------
    // Path and body must agree
    // ---------------------------------------------------------------------

    @Test
    void aReversalWhoseBodyNamesADifferentDamageIsRejected() {
        // The damage id appears twice — in the URL and in the body — and the service reads it from
        // the body. Without this guard, a request could authorize against one record's URL and
        // reverse another.
        ApiException exception = assertThrows(ApiException.class, () ->
                controller.reverse(DAMAGE_ID, reversalRequest(DAMAGE_ID + 1), principal));

        assertEquals("DAMAGE_ID_MISMATCH", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
    }

    @Test
    void aMismatchedReversalReversesNothing() {
        assertThrows(ApiException.class, () ->
                controller.reverse(DAMAGE_ID, reversalRequest(DAMAGE_ID + 1), principal));

        Mockito.verifyNoInteractions(damageService);
    }

    @Test
    void theMismatchIsCaughtBeforeTheCapabilityCheckRuns() {
        // Cheap self-consistency first, then the expensive authorization query. This discloses
        // nothing — the error is about the request contradicting itself, not about whether either
        // damage record exists — so ordering it first is free.
        assertThrows(ApiException.class, () ->
                controller.reverse(DAMAGE_ID, reversalRequest(DAMAGE_ID + 1), principal));

        Mockito.verifyNoInteractions(authorizationService);
    }

    @Test
    void aMatchingIdIsLetThrough() {
        controller.reverse(DAMAGE_ID, reversalRequest(DAMAGE_ID), principal);

        verify(damageService).reverse(eq(CALLER), any());
    }

    // ---------------------------------------------------------------------
    // Idempotency is reported in the status code
    // ---------------------------------------------------------------------

    @Test
    void aFirstDamageWriteAnswers201() {
        assertEquals(HttpStatus.CREATED, controller.create(damageRequest(), principal).getStatusCode());
    }

    @Test
    void aReplayedDamageWriteAnswers200() {
        // The body is identical either way, so the status code is the only signal that this call
        // did not move any stock. A till retrying after a timeout depends on it.
        when(damageService.create(anyString(), any())).thenReturn(response(true));

        assertEquals(HttpStatus.OK, controller.create(damageRequest(), principal).getStatusCode());
    }

    @Test
    void aFirstReversalAnswers201AndAReplayedOneAnswers200() {
        assertEquals(HttpStatus.CREATED,
                controller.reverse(DAMAGE_ID, reversalRequest(DAMAGE_ID), principal).getStatusCode());

        when(damageService.reverse(anyString(), any())).thenReturn(response(true));

        assertEquals(HttpStatus.OK,
                controller.reverse(DAMAGE_ID, reversalRequest(DAMAGE_ID), principal).getStatusCode());
    }

    @Test
    void theServiceResponseIsReturnedUnchangedInBothCases() {
        InventoryDamageResponse created = response(false);
        when(damageService.create(anyString(), any())).thenReturn(created);

        ResponseEntity<InventoryDamageResponse> response = controller.create(damageRequest(), principal);

        assertSame(created, response.getBody());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private InventoryDamageRequest damageRequest() {
        return new InventoryDamageRequest(COMPANY_ID, BRANCH_ID, 10L, 2, 1L,
                "dropped in transit", "tarek", 0, "idem-damage-1");
    }

    private InventoryDamageReversalRequest reversalRequest(long damageId) {
        return new InventoryDamageReversalRequest(COMPANY_ID, BRANCH_ID, damageId, 1L,
                "recorded in error", "idem-reversal-1");
    }

    private InventoryDamageResponse response(boolean replay) {
        return new InventoryDamageResponse(
                "op-1", DAMAGE_ID, 10L, "Cable", -2, 10, 8, 0, 4L,
                "COMPLETED", 55L, 66L,
                new InventoryDamageResponse.FinanceSummary("POSTED", "post-1"),
                replay);
    }
}
