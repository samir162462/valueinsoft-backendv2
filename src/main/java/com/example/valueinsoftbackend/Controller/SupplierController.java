/*
 * Copyright (c) Samir Filifl
 */

package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.InventoryTransaction;
import com.example.valueinsoftbackend.Model.Request.SupplierArchiveRequest;
import com.example.valueinsoftbackend.Model.Request.SupplierCreateRequest;
import com.example.valueinsoftbackend.Model.Request.SupplierProductCreateRequest;
import com.example.valueinsoftbackend.Model.Request.SupplierUpdateRequest;
import com.example.valueinsoftbackend.Model.Response.SupplierAgingResponse;
import com.example.valueinsoftbackend.Model.Response.SupplierAuditResponse;
import com.example.valueinsoftbackend.Model.Response.SupplierReferenceResponse;
import com.example.valueinsoftbackend.Model.Response.SupplierReturnsPageResponse;
import com.example.valueinsoftbackend.Model.Response.SupplierSalesPageResponse;
import com.example.valueinsoftbackend.Model.Response.SupplierStatementResponse;
import com.example.valueinsoftbackend.Model.Supplier;
import com.example.valueinsoftbackend.Model.SupplierBProduct;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import com.example.valueinsoftbackend.Service.SupplierService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@Validated
@RequestMapping("/suppliers")
public class SupplierController {

    private final SupplierService supplierService;
    private final AuthorizationService authorizationService;
    private final TenantScopeGuard tenantScopeGuard;

    public SupplierController(SupplierService supplierService,
                             AuthorizationService authorizationService,
                             TenantScopeGuard tenantScopeGuard) {
        this.supplierService = supplierService;
        this.authorizationService = authorizationService;
        this.tenantScopeGuard = tenantScopeGuard;
    }

    @GetMapping("/all/{companyId}/{branchId}")
    public List<Supplier> getsuppliers(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            Principal principal
    ) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                scope.companyId(),
                branchId,
                "suppliers.account.read"
        );
        return supplierService.getSuppliers(scope.companyId(), branchId);
    }

    @GetMapping("{companyId}/{branchId}/remain/{productId}")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "supplier-product-balance",
            capability = "suppliers.account.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public String getRemaining(
            @PathVariable @Positive int productId,
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        return supplierService.getRemainingAmountByProductId(companyId, branchId, productId).toString();
    }

    @GetMapping("{companyId}{branchId}/remain/{productId}")
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-supplier-balance-compatibility",
            capability = "suppliers.account.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public String getRemainingLegacy(
            @PathVariable @Positive int productId,
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            Principal principal
    ) {
        return getRemaining(productId, companyId, branchId, principal);
    }

    @GetMapping("{companyId}/{branchId}/{supplierId}")
    public Supplier getSupplier(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int supplierId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        return supplierService.getSupplier(companyId, branchId, supplierId);
    }

    @PostMapping("/saveSupplier")
    public ResponseEntity<Object> newSupplier(@Valid @RequestBody SupplierCreateRequest requestBody,
                                              Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                requestBody.getCompanyId(),
                requestBody.getBranchId(),
                "suppliers.account.create"
        );
        String answer = supplierService.createSupplier(requestBody);
        return ResponseEntity.status(HttpStatus.CREATED).body(answer);
    }

    @PostMapping("{companyId}/{branchId}/copyFrom/{sourceBranchId}")
    public Map<String, Object> copySuppliersFromBranch(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int sourceBranchId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.create"
        );
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                sourceBranchId,
                "suppliers.account.read"
        );
        return supplierService.copySuppliersFromBranch(companyId, branchId, sourceBranchId);
    }

    @PutMapping("{companyId}/{branchId}/update/{id}")
    public Map<String, String> updateSupplier(
            @Valid @RequestBody SupplierUpdateRequest supplier,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            @PathVariable("id") @Positive int supplierId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.edit"
        );
        Map<String, String> response = new HashMap<>();
        response.put("Response", supplierService.updateSupplier(companyId, branchId, supplierId, supplier));
        return response;
    }

    @DeleteMapping("{companyId}/{branchId}/delete/{id}")
    public Map<String, Boolean> deleteUser(
            @PathVariable(value = "id") @Positive int supplierId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.delete"
        );
        Map<String, Boolean> response = new HashMap<>();
        response.put("deleted", supplierService.deleteSupplier(companyId, branchId, supplierId));
        return response;
    }

    @GetMapping("{companyId}/{branchId}/{supplierId}/references")
    public SupplierReferenceResponse getSupplierReferences(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        return supplierService.getSupplierReferences(companyId, branchId, supplierId);
    }

    @PostMapping("{companyId}/{branchId}/{supplierId}/archive")
    public Supplier archiveSupplier(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            @Valid @RequestBody SupplierArchiveRequest request,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.edit"
        );
        return supplierService.archiveSupplier(companyId, branchId, supplierId, request);
    }

    @PostMapping("{companyId}/{branchId}/{supplierId}/reactivate")
    public Supplier reactivateSupplier(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.edit"
        );
        return supplierService.reactivateSupplier(companyId, branchId, supplierId);
    }

    @GetMapping("{companyId}/{branchId}/{supplierId}/statement")
    public SupplierStatementResponse getSupplierStatement(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            @RequestParam(value = "fromDate", required = false) LocalDate fromDate,
            @RequestParam(value = "toDate", required = false) LocalDate toDate,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        return supplierService.getSupplierStatement(companyId, branchId, supplierId, fromDate, toDate);
    }

    @GetMapping("{companyId}/{branchId}/{supplierId}/ap-aging")
    public SupplierAgingResponse getSupplierAging(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            @RequestParam(value = "asOfDate", required = false) LocalDate asOfDate,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        return supplierService.getSupplierAging(companyId, branchId, supplierId, asOfDate);
    }

    @GetMapping("{companyId}/{branchId}/{supplierId}/audit")
    public SupplierAuditResponse getSupplierAudit(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int branchId,
            @PathVariable @Positive int companyId,
            @RequestParam(value = "fromDate", required = false) LocalDate fromDate,
            @RequestParam(value = "toDate", required = false) LocalDate toDate,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        return supplierService.getSupplierAudit(companyId, branchId, supplierId, fromDate, toDate, page, size);
    }

    @GetMapping("{companyId}/{branchId}/SupplierSales/{supplierId}")
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-supplier-history-compatibility",
            capability = "suppliers.account.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public ResponseEntity<List<InventoryTransaction>> getSupplierSales(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        String successor = "/suppliers/v2/" + companyId + "/" + branchId + "/"
                + supplierId + "/sales?size=200";
        return deprecatedHistoryResponse(
                successor, supplierService.getSupplierSales(companyId, branchId, supplierId));
    }

    @GetMapping("/v2/{companyId}/{branchId}/{supplierId}/sales")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "supplier-details",
            capability = "suppliers.account.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public SupplierSalesPageResponse getSupplierSalesPage(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant beforeTime,
            @RequestParam(required = false) @Positive Integer beforeId,
            @RequestParam(required = false) @Positive Integer size,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "suppliers.account.read");
        return supplierService.getSupplierSalesPage(
                companyId, branchId, supplierId, beforeTime, beforeId, size);
    }

    @GetMapping("{companyId}/{branchId}/SupplierBProduct/{supplierId}")
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-supplier-history-compatibility",
            capability = "suppliers.account.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public ResponseEntity<List<SupplierBProduct>> getSupplierBProduct(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.read"
        );
        String successor = "/suppliers/v2/" + companyId + "/" + branchId + "/"
                + supplierId + "/returns?size=200";
        return deprecatedHistoryResponse(
                successor, supplierService.getSupplierBoughtProducts(companyId, branchId, supplierId));
    }

    @GetMapping("/v2/{companyId}/{branchId}/{supplierId}/returns")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "supplier-details",
            capability = "suppliers.account.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public SupplierReturnsPageResponse getSupplierReturnsPage(
            @PathVariable @Positive int supplierId,
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant beforeTime,
            @RequestParam(required = false) @Positive Integer beforeId,
            @RequestParam(required = false) @Positive Integer size,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "suppliers.account.read");
        return supplierService.getSupplierReturnsPage(
                companyId, branchId, supplierId, beforeTime, beforeId, size);
    }

    @PostMapping("{companyId}/{branchId}/saveSupplierBProduct/{productId}")
    public ResponseEntity<Object> newSupplierBProduct(
            @PathVariable @Positive int productId,
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @Valid @RequestBody SupplierProductCreateRequest requestBody,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "suppliers.account.edit"
        );
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(supplierService.createSupplierBoughtProduct(companyId, branchId, productId, requestBody));
    }

    private <T> ResponseEntity<List<T>> deprecatedHistoryResponse(String successor, List<T> body) {
        return ResponseEntity.ok()
                .header("Deprecation", "true")
                .header("Sunset", "Wed, 30 Sep 2026 23:59:59 GMT")
                .header("Link", "<" + successor + ">; rel=\"successor-version\"")
                .body(body);
    }
}
