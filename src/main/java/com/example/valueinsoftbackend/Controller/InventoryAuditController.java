package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.InventoryAudit.InventoryAuditPageResponse;
import com.example.valueinsoftbackend.Model.InventoryAudit.InventoryAuditAiAnalysisResponse;
import com.example.valueinsoftbackend.Model.Request.InventoryAudit.InventoryAuditSearchRequest;
import com.example.valueinsoftbackend.Service.inventory.InventoryAuditService;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Operation;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import jakarta.validation.Valid;
import java.security.Principal;
import java.time.format.DateTimeFormatter;

@RestController
@Validated
@RequestMapping({"/api/inventory/audit", "/api/v2/inventory/audit"})
public class InventoryAuditController {

    private final InventoryAuditService inventoryAuditService;
    private final AuthorizationService authorizationService;
    private final HeavyOperationAdmissionController heavyOperations;

    public InventoryAuditController(InventoryAuditService inventoryAuditService,
                                    AuthorizationService authorizationService,
                                    HeavyOperationAdmissionController heavyOperations) {
        this.inventoryAuditService = inventoryAuditService;
        this.authorizationService = authorizationService;
        this.heavyOperations = heavyOperations;
    }

    @PostMapping("/search")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-audit", capability = "inventory.item.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public InventoryAuditPageResponse search(Principal principal,
                                             @Valid @RequestBody InventoryAuditSearchRequest request) {
        return inventoryAuditService.search(principal.getName(), request);
    }

    @PostMapping("/analysis/ai")
    public InventoryAuditAiAnalysisResponse analyzeWithAi(Principal principal,
                                                          @Valid @RequestBody InventoryAuditSearchRequest request) {
        return inventoryAuditService.analyzeWithAi(principal.getName(), request);
    }

    @PostMapping("/export/excel")
    public ResponseEntity<StreamingResponseBody> exportExcel(Principal principal,
                                                             @Valid @RequestBody InventoryAuditSearchRequest request) {
        String fileName = buildFileName("inventory-audit", request, "xlsx");
        authorizeExport(principal, request);
        StreamingResponseBody body = heavyOperations.stream(request.getCompanyId(), Operation.XLSX,
                outputStream -> inventoryAuditService.writeExcel(principal.getName(), request, outputStream));

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
                .body(body);
    }

    @PostMapping("/export/pdf")
    public ResponseEntity<StreamingResponseBody> exportPdf(Principal principal,
                                                           @Valid @RequestBody InventoryAuditSearchRequest request) {
        String fileName = buildFileName("inventory-audit", request, "pdf");
        authorizeExport(principal, request);
        StreamingResponseBody body = heavyOperations.stream(request.getCompanyId(), Operation.PDF,
                outputStream -> inventoryAuditService.writePdf(principal.getName(), request, outputStream));

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
                .body(body);
    }

    private void authorizeExport(Principal principal, InventoryAuditSearchRequest request) {
        authorizationService.assertAuthenticatedCapability(principal.getName(), request.getCompanyId(),
                request.getBranchId(), "inventory.item.read");
        authorizationService.assertAuthenticatedCapability(principal.getName(), request.getCompanyId(),
                request.getBranchId(), "inventory.pricing.cost.read");
    }

    private String buildFileName(String prefix, InventoryAuditSearchRequest request, String extension) {
        String from = request.getFromDate().format(DateTimeFormatter.BASIC_ISO_DATE);
        String to = request.getToDate().format(DateTimeFormatter.BASIC_ISO_DATE);
        return prefix + "-branch-" + request.getBranchId() + "-" + from + "-" + to + "." + extension;
    }
}
