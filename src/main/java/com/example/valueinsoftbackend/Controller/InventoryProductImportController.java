package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmRequest;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportBatchSummaryResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportFileDownloadResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportHistoryResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportMode;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportRowsPageResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportValidateResponse;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Service.inventory.InventoryDraftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.product.ProductImportErrorReportService;
import com.example.valueinsoftbackend.Service.product.ProductImportTemplateService;
import com.example.valueinsoftbackend.Service.product.ProductImportValidationService;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Operation;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import jakarta.validation.constraints.Positive;
import java.nio.charset.StandardCharsets;
import java.security.Principal;

@RestController
@Validated
@RequestMapping({"/api/inventory/products/import", "/api/v2/inventory/products/import"})
public class InventoryProductImportController {

    private static final String ERROR_REPORT_FILE_NAME = "products_import_errors.csv";

    private final ProductImportTemplateService templateService;
    private final ProductImportValidationService validationService;
    private final InventoryDraftService draftService;
    private final ProductImportErrorReportService errorReportService;
    private final AuthorizationService authorizationService;
    private final HeavyOperationAdmissionController heavyOperations;

    public InventoryProductImportController(ProductImportTemplateService templateService,
                                            ProductImportValidationService validationService,
                                            InventoryDraftService draftService,
                                            ProductImportErrorReportService errorReportService,
                                            AuthorizationService authorizationService,
                                            HeavyOperationAdmissionController heavyOperations) {
        this.templateService = templateService;
        this.validationService = validationService;
        this.draftService = draftService;
        this.errorReportService = errorReportService;
        this.authorizationService = authorizationService;
        this.heavyOperations = heavyOperations;
    }

    @GetMapping("/template")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-product-import", capability = "inventory.item.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ResponseEntity<byte[]> downloadTemplate(Principal principal,
                                                   @RequestParam @Positive Integer companyId,
                                                   @RequestParam @Positive Integer branchId,
                                                   @RequestParam(defaultValue = "ADD_ONLY") ProductImportMode mode) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.pricing.cost.read"
        );

        byte[] content = templateService.buildCsvTemplate(companyId, branchId, mode).getBytes(StandardCharsets.UTF_8);
        String fileName = "products_import_sample_5_" + mode.name().toLowerCase() + ".csv";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(fileName).build().toString())
                .body(content);
    }

    @PostMapping(value = "/validate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-product-import", capability = "inventory.item.create", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ProductImportValidateResponse validateImport(Principal principal,
                                                        @RequestParam @Positive Integer companyId,
                                                        @RequestParam @Positive Integer branchId,
                                                        @RequestParam(defaultValue = "ADD_ONLY") ProductImportMode mode,
                                                        @RequestParam(defaultValue = "false") boolean createMissingCategories,
                                                        @RequestParam(defaultValue = "false") boolean createMissingSuppliers,
                                                        @RequestParam(defaultValue = "false") boolean allowSellingBelowPurchase,
                                                        @RequestParam("file") MultipartFile file) {
        assertImportModeCapability(principal.getName(), companyId, branchId, mode);

        return heavyOperations.execute(companyId, Operation.IMPORT, () -> validationService.validate(
                principal.getName(), companyId, branchId, mode, createMissingCategories,
                createMissingSuppliers, allowSellingBelowPurchase, file));
    }

    @GetMapping("/{batchId}/rows")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-product-import", capability = "inventory.item.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ProductImportRowsPageResponse previewRows(Principal principal,
                                                     @RequestParam @Positive Integer companyId,
                                                     @RequestParam @Positive Integer branchId,
                                                     @PathVariable @Positive Long batchId,
                                                     @RequestParam(required = false) String status,
                                                     @RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "50") int size) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );

        return validationService.rows(companyId, batchId, status, page, size);
    }

    @GetMapping("/history")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-product-import", capability = "inventory.item.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ProductImportHistoryResponse history(Principal principal,
                                                @RequestParam @Positive Integer companyId,
                                                @RequestParam @Positive Integer branchId,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );

        return validationService.history(companyId, branchId, page, size);
    }

    @GetMapping("/{batchId}/summary")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-product-import", capability = "inventory.item.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ProductImportBatchSummaryResponse batchSummary(Principal principal,
                                                          @RequestParam @Positive Integer companyId,
                                                          @RequestParam @Positive Integer branchId,
                                                          @PathVariable @Positive Long batchId) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );

        ProductImportBatchSummaryResponse summary = validationService.summary(companyId, batchId);
        if (!Integer.valueOf(branchId).equals(summary.branchId())) {
            throw new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                    org.springframework.http.HttpStatus.NOT_FOUND,
                    "IMPORT_BATCH_NOT_FOUND",
                    "Import batch was not found");
        }
        return summary;
    }

    @PostMapping("/{batchId}/confirm")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-product-import", capability = "inventory.draft.submit", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public InventoryDraftModels.DraftResponse confirmImport(Principal principal,
                                                      @RequestParam @Positive Integer companyId,
                                                      @RequestParam @Positive Integer branchId,
                                                      @PathVariable @Positive Long batchId,
                                                      @RequestHeader("Idempotency-Key") String idempotencyKey,
                                                      @RequestBody(required = false) ProductImportConfirmRequest confirmRequest) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "inventory.draft.create");
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "inventory.draft.submit");
        return heavyOperations.execute(companyId, Operation.IMPORT, () ->
                draftService.createAndSubmitImport(principal.getName(), companyId, branchId,
                        batchId, confirmRequest, idempotencyKey));
    }

    @GetMapping("/{batchId}/errors.csv")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-product-import", capability = "inventory.item.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ResponseEntity<StreamingResponseBody> downloadErrorReport(Principal principal,
                                                      @RequestParam @Positive Integer companyId,
                                                      @RequestParam @Positive Integer branchId,
                                                      @PathVariable @Positive Long batchId) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );

        errorReportService.assertBatchAccess(companyId, branchId, batchId);
        StreamingResponseBody content = heavyOperations.stream(companyId, Operation.CSV,
                output -> errorReportService.writeErrorReportCsv(companyId, branchId, batchId, output));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(ERROR_REPORT_FILE_NAME).build().toString())
                .body(content);
    }

    @GetMapping("/{batchId}/files/{fileType}/download-url")
    public ProductImportFileDownloadResponse fileDownloadUrl(Principal principal,
                                                             @RequestParam @Positive Integer companyId,
                                                             @RequestParam @Positive Integer branchId,
                                                             @PathVariable @Positive Long batchId,
                                                             @PathVariable String fileType) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );

        return validationService.fileDownloadUrl(companyId, branchId, batchId, fileType);
    }

    private void assertImportModeCapability(String principalName, int companyId, int branchId, ProductImportMode mode) {
        switch (mode) {
            case ADD_ONLY -> authorizationService.assertAuthenticatedCapability(
                    principalName, companyId, branchId, "inventory.item.create");
            case UPDATE_ONLY -> authorizationService.assertAuthenticatedCapability(
                    principalName, companyId, branchId, "inventory.item.edit");
            case UPSERT -> {
                authorizationService.assertAuthenticatedCapability(
                        principalName, companyId, branchId, "inventory.item.create");
                authorizationService.assertAuthenticatedCapability(
                        principalName, companyId, branchId, "inventory.item.edit");
            }
        }
    }
}
