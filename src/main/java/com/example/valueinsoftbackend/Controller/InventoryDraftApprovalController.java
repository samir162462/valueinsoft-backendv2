package com.example.valueinsoftbackend.Controller;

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
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@Validated
@RequestMapping("/api/v2/inventory/draft-approvals")
@Tag(name = "Inventory draft approvals", description = "Checker-only product draft approval queue")
public class InventoryDraftApprovalController {
    private final InventoryDraftService service;
    private final AuthorizationService authorization;

    public InventoryDraftApprovalController(InventoryDraftService service, AuthorizationService authorization) {
        this.service = service;
        this.authorization = authorization;
    }

    @GetMapping
    public InventoryDraftModels.PageResponse list(
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @RequestParam(required = false) InventoryDraftStatus status,
            @RequestParam(defaultValue = "false") boolean history,
            @RequestParam(required = false) InventoryDraftKind kind,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") @PositiveOrZero int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(200) int size,
            Principal principal) {
        authorizeChecker(principal, companyId, branchId, "inventory.draft.approve");
        return service.list(principal.getName(), companyId, branchId, status, kind, search, page, size, true, history);
    }

    @GetMapping("/counts")
    public InventoryDraftModels.ApprovalCounts counts(
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorizeChecker(principal, companyId, branchId, "inventory.draft.approve");
        return service.approvalCounts(principal.getName(), companyId, branchId);
    }

    @GetMapping("/{documentId}")
    public InventoryDraftModels.DraftResponse detail(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorizeChecker(principal, companyId, branchId, "inventory.draft.approve");
        return service.detail(principal.getName(), companyId, branchId, documentId);
    }

    @GetMapping("/{documentId}/activity")
    public List<InventoryDraftModels.ActivityResponse> activity(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorizeChecker(principal, companyId, branchId, "inventory.draft.approve");
        return service.activity(principal.getName(), companyId, branchId, documentId);
    }

    @PostMapping("/{documentId}/approve")
    public InventoryDraftModels.DraftResponse approve(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.CommandRequest request,
            Principal principal) {
        authorizeChecker(principal, companyId, branchId, "inventory.draft.approve");
        return service.approve(principal.getName(), companyId, branchId, documentId, request);
    }

    @PostMapping("/{documentId}/reject")
    public InventoryDraftModels.DraftResponse reject(
            @PathVariable @Positive long documentId,
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.RejectRequest request,
            Principal principal) {
        authorizeChecker(principal, companyId, branchId, "inventory.draft.reject");
        return service.reject(principal.getName(), companyId, branchId, documentId, request);
    }

    @GetMapping("/policy")
    public InventoryDraftModels.PolicyResponse policy(
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            Principal principal) {
        authorization.assertAuthenticatedCapability(principal.getName(), companyId, branchId,
                "inventory.draft.read");
        return service.policy(principal.getName(), companyId, branchId);
    }

    @PutMapping("/policy")
    public InventoryDraftModels.PolicyResponse updatePolicy(
            @RequestParam @Positive int companyId,
            @RequestParam @Positive int branchId,
            @Valid @RequestBody InventoryDraftModels.PolicyUpdateRequest request,
            Principal principal) {
        authorization.assertAuthenticatedCapability(principal.getName(), companyId, null,
                "inventory.draft.policy.manage");
        return service.updatePolicy(principal.getName(), companyId, branchId, request);
    }

    private void authorizeChecker(Principal principal, int companyId, int branchId, String decisionCapability) {
        authorization.assertAuthenticatedCapability(principal.getName(), companyId, branchId, "inventory.draft.read");
        authorization.assertAuthenticatedCapability(principal.getName(), companyId, branchId, decisionCapability);
        authorization.assertAuthenticatedCapability(principal.getName(), companyId, branchId, "inventory.pricing.cost.read");
    }
}
