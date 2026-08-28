package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentStatus;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentType;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationModels;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryQuantityDirection;
import com.example.valueinsoftbackend.Service.inventory.InventoryOperationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryOperationControllerTest {

    private InventoryOperationService service;
    private AuthorizationService authorizationService;
    private InventoryOperationController controller;

    @BeforeEach
    void setUp() {
        service = mock(InventoryOperationService.class);
        authorizationService = mock(AuthorizationService.class);
        controller = new InventoryOperationController(service, authorizationService);
    }

    @Test
    void createAuthorizesBranchAndUsesReplayAwareHttpStatus() {
        Principal principal = () -> "inventory.clerk";
        InventoryOperationModels.CreateRequest request = createRequest();
        InventoryOperationModels.DetailResponse response = detail(InventoryDocumentStatus.DRAFT, 0L);
        when(service.createDraft("inventory.clerk", request))
                .thenReturn(new InventoryOperationService.CommandResult(response, false));

        ResponseEntity<InventoryOperationModels.DetailResponse> result =
                controller.create(request, principal);

        assertEquals(HttpStatus.CREATED, result.getStatusCode());
        assertSame(response, result.getBody());
        verify(authorizationService).assertAuthenticatedCapability(
                "inventory.clerk", 11, 7, "inventory.operation.create");
    }

    @Test
    void submitUsesSubmitCapabilityAndLifecycleHasNoCompletionEndpoints() {
        Principal principal = () -> "inventory.clerk";
        InventoryOperationModels.TransitionRequest request =
                new InventoryOperationModels.TransitionRequest(0L, "submit-42", null);
        InventoryOperationModels.DetailResponse response =
                detail(InventoryDocumentStatus.APPROVED, 1L);
        when(service.submit("inventory.clerk", 11, 7, 42L, request))
                .thenReturn(new InventoryOperationService.CommandResult(response, false));

        InventoryOperationModels.DetailResponse result =
                controller.submit(42L, 11, 7, request, principal);

        assertSame(response, result);
        verify(authorizationService).assertAuthenticatedCapability(
                "inventory.clerk", 11, 7, "inventory.operation.read");
        verify(authorizationService).assertAuthenticatedCapability(
                "inventory.clerk", 11, 7, "inventory.operation.submit");
        Set<String> methodNames = Arrays.stream(InventoryOperationController.class.getDeclaredMethods())
                .map(java.lang.reflect.Method::getName)
                .collect(java.util.stream.Collectors.toSet());
        assertFalse(methodNames.contains("complete"));
        assertFalse(methodNames.contains("reverse"));
    }

    private InventoryOperationModels.CreateRequest createRequest() {
        return new InventoryOperationModels.CreateRequest(
                11, 7, InventoryDocumentType.RECEIPT,
                null, null, LocalDate.of(2026, 7, 29),
                null, null, "EGP", null, "create-42",
                List.of(new InventoryOperationModels.LineRequest(
                        101L, InventoryQuantityDirection.IN, BigDecimal.TEN,
                        "PCS", null, null)),
                List.of()
        );
    }

    private InventoryOperationModels.DetailResponse detail(
            InventoryDocumentStatus status,
            long version) {
        OffsetDateTime now = OffsetDateTime.parse("2026-07-29T10:15:30+02:00");
        InventoryOperationModels.SummaryResponse summary =
                new InventoryOperationModels.SummaryResponse(
                        42L, "REC-2026-7-000042", InventoryDocumentType.RECEIPT,
                        status, false, 11, 7, null, null,
                        LocalDate.of(2026, 7, 29), null, null, null,
                        1, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN,
                        "EGP", null, null, "inventory.clerk",
                        now, now, null, null, null, null, version, Set.of()
                );
        return InventoryOperationModels.DetailResponse.from(summary, List.of(), List.of());
    }
}
