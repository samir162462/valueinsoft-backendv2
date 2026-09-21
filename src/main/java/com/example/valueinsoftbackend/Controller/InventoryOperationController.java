package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentStatus;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentType;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationModels;
import com.example.valueinsoftbackend.Service.inventory.InventoryOperationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

@RestController
@Validated
@RequestMapping("/api/v2/inventory/operations")
@Tag(name = "Inventory API v2", description = "Branch inventory document lifecycle")
public class InventoryOperationController {

    private final InventoryOperationService service;
    private final AuthorizationService authorizationService;

    public InventoryOperationController(InventoryOperationService service,
                                        AuthorizationService authorizationService) {
        this.service = service;
        this.authorizationService = authorizationService;
    }

    @PostMapping
    @Operation(summary = "Create an idempotent draft inventory operation")
    public ResponseEntity<InventoryOperationModels.DetailResponse> create(
            @Valid @RequestBody InventoryOperationModels.CreateRequest request,
            Principal principal) {
        authorize(principal, request.companyId(), request.branchId(), "inventory.operation.create");
        InventoryOperationService.CommandResult result = service.createDraft(principal.getName(), request);
        return ResponseEntity.status(result.replay() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(result.response());
    }

    @GetMapping
    @Operation(summary = "List branch inventory operations")
    public InventoryOperationModels.PageResponse list(
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @RequestParam(required = false) InventoryDocumentStatus status,
            @RequestParam(required = false) InventoryDocumentType type,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") @PositiveOrZero int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(200) int size,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.operation.read");
        return service.list(principal.getName(), companyId, branchId, status, type, search, page, size);
    }

    @GetMapping("/{documentId}")
    @Operation(summary = "Get inventory operation detail")
    public InventoryOperationModels.DetailResponse detail(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.operation.read");
        return service.detail(principal.getName(), companyId, branchId, documentId);
    }

    @GetMapping("/{documentId}/activity")
    @Operation(summary = "Get append-only inventory operation activity")
    public List<InventoryOperationModels.ActivityResponse> activity(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.operation.read");
        return service.activity(principal.getName(), companyId, branchId, documentId);
    }

    @PostMapping("/{documentId}/submit")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-operations", capability = "inventory.operation.submit", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public InventoryOperationModels.DetailResponse submit(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryOperationModels.TransitionRequest request,
            Principal principal) {
        authorizeAction(principal, companyId, branchId, "inventory.operation.submit");
        return service.submit(principal.getName(), companyId, branchId, documentId, request).response();
    }

    @PostMapping("/{documentId}/approve")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-operations", capability = "inventory.operation.approve", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public InventoryOperationModels.DetailResponse approve(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryOperationModels.TransitionRequest request,
            Principal principal) {
        authorizeAction(principal, companyId, branchId, "inventory.operation.approve");
        return service.approve(principal.getName(), companyId, branchId, documentId, request).response();
    }

    @PostMapping("/{documentId}/start")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-operations", capability = "inventory.operation.start", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public InventoryOperationModels.DetailResponse start(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryOperationModels.TransitionRequest request,
            Principal principal) {
        authorizeAction(principal, companyId, branchId, "inventory.operation.start");
        return service.start(principal.getName(), companyId, branchId, documentId, request).response();
    }

    @PostMapping("/{documentId}/cancel")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-operations", capability = "inventory.operation.cancel", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public InventoryOperationModels.DetailResponse cancel(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryOperationModels.TransitionRequest request,
            Principal principal) {
        authorizeAction(principal, companyId, branchId, "inventory.operation.cancel");
        return service.cancel(principal.getName(), companyId, branchId, documentId, request).response();
    }

    private void authorize(Principal principal, int companyId, int branchId, String capability) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, capability);
    }

    private void authorizeAction(Principal principal,
                                 int companyId,
                                 int branchId,
                                 String actionCapability) {
        authorize(principal, companyId, branchId, "inventory.operation.read");
        authorize(principal, companyId, branchId, actionCapability);
    }
}
