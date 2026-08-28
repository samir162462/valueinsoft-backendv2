package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.AcquisitionSource;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptOperationMode;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptRequest;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@Validated
@RequestMapping({"/api/inventory/products", "/api/v2/inventory/products"})
@Tag(name = "Inventory API v2", description = "Idempotent inventory receipt commands")
public class InventoryProductReceiptController {

    private final InventoryDraftService draftService;
    private final AuthorizationService authorizationService;

    public InventoryProductReceiptController(InventoryDraftService draftService,
                                             AuthorizationService authorizationService) {
        this.draftService = draftService;
        this.authorizationService = authorizationService;
    }

    @PostMapping("/receipts")
    @Operation(summary = "Receive stock for a new or existing product")
    public ResponseEntity<InventoryDraftModels.DraftResponse> receiveProduct(
            @Valid @RequestBody ProductReceiptRequest request, Principal principal) {
        if (request.getOperationMode() == ProductReceiptOperationMode.CREATE_PRODUCT_AND_RECEIVE) {
            authorizationService.assertAuthenticatedCapability(
                    principal.getName(),
                    request.getCompanyId(),
                    request.getBranchId(),
                    "inventory.item.create");
        }
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                request.getCompanyId(),
                request.getBranchId(),
                "inventory.draft.create");
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), request.getCompanyId(), request.getBranchId(),
                "inventory.draft.submit");
        boolean clientTradeIn = request.getReceipt() != null
                && AcquisitionSource.defaultIfNull(request.getReceipt().getAcquisitionSource()).isClientTradeIn();
        if (clientTradeIn) {
            authorizationService.assertAuthenticatedCapability(
                    principal.getName(),
                    request.getCompanyId(),
                    request.getBranchId(),
                    "clients.tradein.create");
        } else {
            authorizationService.assertAuthenticatedCapability(
                    principal.getName(),
                    request.getCompanyId(),
                    request.getBranchId(),
                    "suppliers.account.edit");
        }
        InventoryDraftModels.DraftResponse response = draftService.createAndSubmitReceipt(
                principal.getName(), request);
        HttpStatus status = response.status() == InventoryDraftStatus.PENDING_APPROVAL
                ? HttpStatus.ACCEPTED : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(response);
    }
}
