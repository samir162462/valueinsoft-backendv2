package com.example.valueinsoftbackend.Controller.MoneyController;

import com.example.valueinsoftbackend.Model.Request.SupplierReceiptCreateRequest;
import com.example.valueinsoftbackend.Model.Sales.SupplierReceipt;
import com.example.valueinsoftbackend.Model.Response.SupplierReceiptsPageResponse;
import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.SupplierReceiptService;
import com.example.valueinsoftbackend.notification.producer.NotificationPilotIntegrationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.time.Instant;
import java.util.List;

@RestController
@Validated
@RequestMapping("/SR")
public class SupplierReceiptController {

    private final SupplierReceiptService supplierReceiptService;
    private final AuthorizationService authorizationService;
    private NotificationPilotIntegrationService notificationPilotIntegrationService;

    public SupplierReceiptController(SupplierReceiptService supplierReceiptService,
                                     AuthorizationService authorizationService) {
        this.supplierReceiptService = supplierReceiptService;
        this.authorizationService = authorizationService;
    }

    @Autowired(required = false)
    void setNotificationPilotIntegrationService(
            NotificationPilotIntegrationService notificationPilotIntegrationService) {
        this.notificationPilotIntegrationService = notificationPilotIntegrationService;
    }

    private void authorizeHistory(Principal principal, int companyId, Integer branchId) {
        authorizationService.assertAuthenticatedCapability(principal.getName(), companyId, branchId, "finance.entry.read");
        if (branchId == null) {
            for (int branch : supplierReceiptService.companyBranches(companyId)) {
                authorizationService.assertAuthenticatedCapability(principal.getName(), companyId, branch, "finance.entry.read");
            }
        }
    }

    @RequestMapping(value = "/retrieve/{companyId}/{supplierId}", method = RequestMethod.GET)
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-supplier-receipts-compatibility",
            capability = "finance.entry.read",
            dataScope = EndpointOwnership.DataScope.COMPANY,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public ResponseEntity<Object> supplierReceipts(@PathVariable @Positive int companyId,
                                                   @PathVariable @Positive int supplierId,
                                                   @RequestParam(required = false) @Positive Integer branchId,
                                                   Principal principal) {
        authorizeHistory(principal, companyId, branchId);
        String successor = "/SR/v2/" + companyId + "/" + supplierId + "?size=200" + (branchId == null ? "" : "&branchId=" + branchId);
        return ResponseEntity.ok()
                .header("Deprecation", "true")
                .header("Sunset", "Wed, 30 Sep 2026 23:59:59 GMT")
                .header("Link", "<" + successor + ">; rel=\"successor-version\"")
                .body(supplierReceiptService.getSupplierReceipts(companyId, supplierId, branchId));
    }

    @GetMapping("/v2/{companyId}/{supplierId}")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "supplier-details",
            capability = "finance.entry.read",
            dataScope = EndpointOwnership.DataScope.COMPANY
    )
    public SupplierReceiptsPageResponse supplierReceiptsPage(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int supplierId,
            @RequestParam(required = false) @Positive Integer branchId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant beforeTime,
            @RequestParam(required = false) @Positive Integer beforeId,
            @RequestParam(required = false) @Positive Integer size,
            Principal principal) {
        authorizeHistory(principal, companyId, branchId);
        return supplierReceiptService.getSupplierReceiptsPage(
                companyId, supplierId, branchId, beforeTime, beforeId, size);
    }

    @RequestMapping(value = "/add/{companyId}", method = RequestMethod.POST)
    public ResponseEntity<Object> addSupplierReceipts(@PathVariable @Positive int companyId,
                                                      @Valid @RequestBody SupplierReceiptCreateRequest supplierReceipt,
                                                      Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                supplierReceipt.getBranchId(),
                "finance.entry.create"
        );
        SupplierReceipt created = supplierReceiptService.addSupplierReceipt(companyId, supplierReceipt);
        if (notificationPilotIntegrationService != null) {
            notificationPilotIntegrationService.afterFinancePaymentSent(
                    companyId,
                    created.getBranchId(),
                    created.getSrId(),
                    "supplier_payment",
                    created.getAmountPaid(),
                    supplierReceipt.getCurrencyCode(),
                    principal.getName());
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }
}
