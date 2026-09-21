package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftKind;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@Validated
@RequestMapping("/api/v2/inventory/drafts")
@Tag(name = "Inventory product drafts", description = "Maker inventory product draft workflow")
public class InventoryDraftController {
    private final InventoryDraftService service;
    private final AuthorizationService authorization;

    public InventoryDraftController(InventoryDraftService service, AuthorizationService authorization) {
        this.service = service;
        this.authorization = authorization;
    }

    @PostMapping
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-drafts", capability = "inventory.draft.create", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ResponseEntity<InventoryDraftModels.DraftResponse> create(
            @Valid @RequestBody InventoryDraftModels.CreateRequest request, Principal principal) {
        authorize(principal, request.companyId(), request.branchId(), "inventory.draft.create");
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(principal.getName(), request));
    }

    @GetMapping
    public InventoryDraftModels.PageResponse list(
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @RequestParam(required = false) InventoryDraftStatus status,
            @RequestParam(required = false) InventoryDraftKind kind,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") @PositiveOrZero int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(200) int size,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.read");
        return service.list(principal.getName(), companyId, branchId, status, kind, search, page, size, false, false);
    }

    @GetMapping("/{documentId}")
    public InventoryDraftModels.DraftResponse detail(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.read");
        return service.detail(principal.getName(), companyId, branchId, documentId);
    }

    @GetMapping("/{documentId}/activity")
    public List<InventoryDraftModels.ActivityResponse> activity(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.read");
        return service.activity(principal.getName(), companyId, branchId, documentId);
    }

    @PutMapping("/{documentId}")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-drafts", capability = "inventory.draft.edit", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public InventoryDraftModels.DraftResponse update(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.UpdateRequest request,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.edit");
        return service.update(principal.getName(), companyId, branchId, documentId, request);
    }

    @PostMapping("/{documentId}/submit")
    public InventoryDraftModels.DraftResponse submit(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.CommandRequest request,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.submit");
        return service.submit(principal.getName(), companyId, branchId, documentId, request);
    }

    @PostMapping("/{documentId}/withdraw")
    public InventoryDraftModels.DraftResponse withdraw(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.CommandRequest request,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.submit");
        return service.withdraw(principal.getName(), companyId, branchId, documentId, request);
    }

    @PostMapping("/{documentId}/cancel")
    public InventoryDraftModels.DraftResponse cancel(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.CommandRequest request,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.cancel");
        return service.cancel(principal.getName(), companyId, branchId, documentId, request);
    }

    @PostMapping("/{documentId}/clone")
    public ResponseEntity<InventoryDraftModels.DraftResponse> cloneDraft(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.CommandRequest request,
            Principal principal) {
        authorize(principal, companyId, branchId, "inventory.draft.create");
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.cloneDraft(principal.getName(), companyId, branchId, documentId, request));
    }

    private void authorize(Principal principal, int companyId, int branchId, String capability) {
        authorization.assertAuthenticatedCapability(principal.getName(), companyId, branchId, capability);
    }
}
