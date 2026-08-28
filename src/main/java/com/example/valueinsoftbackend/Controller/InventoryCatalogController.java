package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogLifecycleRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogProductSaveRequest;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Service.inventory.InventoryCatalogService;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;
import java.util.Map;

@RestController
@Validated
@RequestMapping({"/api/inventory/catalog", "/api/v2/inventory/catalog"})
@Tag(name = "Inventory Catalog Phase 3", description = "Product master data, variants, UOM, barcodes, and lifecycle")
public class InventoryCatalogController {

    private final InventoryCatalogService service;
    private final InventoryDraftService draftService;
    private final AuthorizationService authorizationService;
    private final TenantScopeGuard tenantScopeGuard;

    public InventoryCatalogController(InventoryCatalogService service,
                                      InventoryDraftService draftService,
                                      AuthorizationService authorizationService,
                                      TenantScopeGuard tenantScopeGuard) {
        this.service = service;
        this.draftService = draftService;
        this.authorizationService = authorizationService;
        this.tenantScopeGuard = tenantScopeGuard;
    }

    @GetMapping("/metadata")
    @Operation(summary = "Get brands, tags, units, templates, and selectable catalog products")
    public Map<String, Object> metadata(Principal principal,
                                        @RequestParam @Positive Integer companyId,
                                        @RequestParam @Positive Integer branchId) {
        TenantScopeGuard.ResolvedTenantScope scope = authorize(principal, companyId, branchId, "inventory.item.read");
        return service.metadata(scope.companyId(), scope.branchId());
    }

    @GetMapping("/products/{productId}")
    @Operation(summary = "Get the complete product catalog aggregate")
    public Map<String, Object> getProduct(Principal principal,
                                          @PathVariable @Positive long productId,
                                          @RequestParam @Positive Integer companyId,
                                          @RequestParam @Positive Integer branchId) {
        TenantScopeGuard.ResolvedTenantScope scope = authorize(principal, companyId, branchId, "inventory.item.read");
        Map<String, Object> response = service.get(scope.companyId(), scope.branchId(), productId);
        redactCostIfRequired(principal, scope, response);
        return response;
    }

    @PostMapping("/products")
    @Operation(summary = "Create a complete product catalog aggregate")
    public InventoryDraftModels.DraftResponse createProduct(
            Principal principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody InventoryCatalogProductSaveRequest request) {
        TenantScopeGuard.ResolvedTenantScope scope = authorize(
                principal, request.getCompanyId(), request.getBranchId(), "inventory.item.create");
        authorizationService.assertAuthenticatedCapability(principal.getName(), scope.companyId(),
                scope.branchId(), "inventory.draft.create");
        authorizationService.assertAuthenticatedCapability(principal.getName(), scope.companyId(),
                scope.branchId(), "inventory.draft.submit");
        request.setCompanyId(scope.companyId());
        request.setBranchId(scope.branchId());
        return draftService.createAndSubmitCatalog(principal.getName(), request, idempotencyKey);
    }

    @PutMapping("/products/{productId}")
    @Operation(summary = "Update a complete product catalog aggregate with optimistic locking")
    public Map<String, Object> updateProduct(Principal principal,
                                             @PathVariable @Positive long productId,
                                             @Valid @RequestBody InventoryCatalogProductSaveRequest request) {
        TenantScopeGuard.ResolvedTenantScope scope = authorize(
                principal, request.getCompanyId(), request.getBranchId(), "inventory.item.edit");
        request.setCompanyId(scope.companyId());
        request.setBranchId(scope.branchId());
        Map<String, Object> response = service.update(
                productId, request, principal.getName(), canViewCost(principal, scope));
        redactCostIfRequired(principal, scope, response);
        return response;
    }

    @PutMapping("/products/{productId}/lifecycle")
    @Operation(summary = "Change lifecycle status; stock-bearing archives require forceWithStock and a reason")
    public Map<String, Object> changeLifecycle(Principal principal,
                                               @PathVariable @Positive long productId,
                                               @Valid @RequestBody InventoryCatalogLifecycleRequest request) {
        TenantScopeGuard.ResolvedTenantScope scope = authorize(
                principal, request.getCompanyId(), request.getBranchId(), "inventory.item.edit");
        request.setCompanyId(scope.companyId());
        request.setBranchId(scope.branchId());
        Map<String, Object> response = service.changeLifecycle(productId, request, principal.getName());
        redactCostIfRequired(principal, scope, response);
        return response;
    }

    private TenantScopeGuard.ResolvedTenantScope authorize(Principal principal,
                                                            Integer companyId,
                                                            Integer branchId,
                                                            String capability) {
        TenantScopeGuard.ResolvedTenantScope scope = tenantScopeGuard.requireScope(
                principal.getName(), companyId, branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), scope.companyId(), scope.branchId(), capability);
        return scope;
    }

    @SuppressWarnings("unchecked")
    private void redactCostIfRequired(Principal principal,
                                      TenantScopeGuard.ResolvedTenantScope scope,
                                      Map<String, Object> response) {
        boolean canViewCost = canViewCost(principal, scope);
        if (canViewCost || response == null) {
            return;
        }
        response.put("buyPrice", null);
        Object units = response.get("units");
        if (units instanceof List<?> rows) {
            rows.forEach(row -> {
                if (row instanceof Map<?, ?> map) {
                    ((Map<String, Object>) map).put("purchasePrice", null);
                }
            });
        }
    }

    private boolean canViewCost(Principal principal, TenantScopeGuard.ResolvedTenantScope scope) {
        return authorizationService.hasAuthenticatedCapability(
                principal.getName(),
                scope.companyId(),
                scope.branchId(),
                "inventory.pricing.cost.read"
        );
    }
}
