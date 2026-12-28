package com.example.valueinsoftbackend.Controller.posController;


import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Product;
import com.example.valueinsoftbackend.Model.ProductFilter;
import com.example.valueinsoftbackend.Model.Request.ProductCatalogExportRequest;
import com.example.valueinsoftbackend.Model.Request.Inventory.ProductTrackingTypeChangeRequest;
import com.example.valueinsoftbackend.Model.Request.PosQuickItemRequest;
import com.example.valueinsoftbackend.Model.ResponseModel.ProductOperationResponse;
import com.example.valueinsoftbackend.Model.Util.ProductUtilNames;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.inventory.InventoryTemplateMetadataService;
import com.example.valueinsoftbackend.Service.product.ProductCatalogExportService;
import com.example.valueinsoftbackend.Service.product.ProductService;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Operation;
import com.example.valueinsoftbackend.Service.SerializedInventoryService;
import com.example.valueinsoftbackend.util.PageHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.List;

@Slf4j
@RestController
@Validated
@RequestMapping("/products")
public class ProductController {

    private final ProductService productService;
    private final InventoryTemplateMetadataService inventoryTemplateMetadataService;
    private final SerializedInventoryService serializedInventoryService;
    private final AuthorizationService authorizationService;
    private final ProductCatalogExportService productCatalogExportService;
    private final HeavyOperationAdmissionController heavyOperations;

    @Autowired
    public ProductController(ProductService productService,
                             InventoryTemplateMetadataService inventoryTemplateMetadataService,
                             SerializedInventoryService serializedInventoryService,
                             AuthorizationService authorizationService,
                             ProductCatalogExportService productCatalogExportService,
                             HeavyOperationAdmissionController heavyOperations) {
        this.productService = productService;
        this.inventoryTemplateMetadataService = inventoryTemplateMetadataService;
        this.serializedInventoryService = serializedInventoryService;
        this.authorizationService = authorizationService;
        this.productCatalogExportService = productCatalogExportService;
        this.heavyOperations = heavyOperations;
    }

    @RequestMapping(path = "/search/{searchType}/{companyId}/{branchId}/{text}/{selectedPageNumber}", method = RequestMethod.GET)
    public Object getProducts(@PathVariable("companyId") @Positive int companyId,
                              @PathVariable("branchId") @Pattern(regexp = "\\d+", message = "branchId must be numeric") String branchId,
                              @PathVariable("searchType") String searchType,
                              @PathVariable("text") String text,
                              @PathVariable("selectedPageNumber") @Positive int selectedPageNumber,
                              Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                Integer.parseInt(branchId),
                "inventory.item.read"
        );
        log.info("getProducts called with searchType={}, companyId={}, branchId={}, text={}, page={}",
                searchType, companyId, branchId, text, selectedPageNumber);

        PageHandler pageHandler = new PageHandler("productId", selectedPageNumber, 10);

        switch (searchType) {
            case "dir":
                return productService.searchProductsByText(text.split("\\s+"), branchId, companyId, null, pageHandler);
            case "comName":
                return productService.searchProductsByCompanyName(text.trim(), branchId, companyId, null, pageHandler);
            case "Barcode":
                return productService.getProductsByBarcode(text.trim(), branchId, companyId);
            case "allData":
                throw new IllegalArgumentException("allData requires filter search endpoint");
            default:
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SEARCH_TYPE", "Unsupported product search type");
        }
    }

    @PostMapping(path = "/search/{searchType}/{companyId}/{branchId}/{text}/filter/{pageNumber}")
    public Object getProductsBySearchFilter(@PathVariable("companyId") @Positive int companyId,
                                            @PathVariable("branchId") @Pattern(regexp = "\\d+", message = "branchId must be numeric") String branchId,
                                            @PathVariable("searchType") String searchType,
                                            @PathVariable("text") String text,
                                            @PathVariable("pageNumber") @Positive int pageNumber,
                                            @Valid @RequestBody ProductFilter productFilter,
                                            Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                Integer.parseInt(branchId),
                "inventory.item.read"
        );
        log.info("getProductsBySearchFilter called with searchType={}, companyId={}, branchId={}, text={}, page={}",
                searchType, companyId, branchId, text, pageNumber);

        PageHandler pageHandler = new PageHandler("productId", pageNumber, 10);

        switch (searchType) {
            case "dir":
                return productService.searchProductsByText(text.split("\\s+"), branchId, companyId, productFilter, pageHandler);
            case "comName":
                return productService.searchProductsByCompanyName(text.trim(), branchId, companyId, productFilter, pageHandler);
            case "shortCate":
                throw new IllegalArgumentException("shortCate search is not implemented");
            case "allData":
                return productService.getProductsAllRange(branchId, companyId, productFilter);
            default:
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SEARCH_TYPE", "Unsupported product search type");
        }
    }

    @PostMapping("/export/excel")
    public ResponseEntity<StreamingResponseBody> exportProductsExcel(@Valid @RequestBody ProductCatalogExportRequest request,
                                                                     Principal principal) {
        authorizeCatalogExport(principal, request);
        StreamingResponseBody body = heavyOperations.stream(request.getCompanyId(), Operation.XLSX,
                outputStream -> productCatalogExportService.writeExcel(principal.getName(), request, outputStream));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(buildExportFileName(request, "xlsx")).build().toString())
                .body(body);
    }

    @PostMapping("/export/pdf")
    public ResponseEntity<StreamingResponseBody> exportProductsPdf(@Valid @RequestBody ProductCatalogExportRequest request,
                                                                   Principal principal) {
        authorizeCatalogExport(principal, request);
        StreamingResponseBody body = heavyOperations.stream(request.getCompanyId(), Operation.PDF,
                outputStream -> productCatalogExportService.writePdf(principal.getName(), request, outputStream));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(buildExportFileName(request, "pdf")).build().toString())
                .body(body);
    }

    private void authorizeCatalogExport(Principal principal, ProductCatalogExportRequest request) {
        authorizationService.assertAuthenticatedCapability(principal.getName(), request.getCompanyId(),
                request.getBranchId(), "inventory.item.read");
        authorizationService.assertAuthenticatedCapability(principal.getName(), request.getCompanyId(),
                request.getBranchId(), "inventory.pricing.cost.read");
    }

    @GetMapping("{companyId}/{branchId}/{productId}")
    public Product productById(@PathVariable("companyId") @Positive int companyId,
                               @PathVariable("branchId") @Positive int branchId,
                               @PathVariable("productId") @Positive int productId,
                               Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );
        return productService.getProductById(productId, branchId, companyId);
    }

    @PostMapping("{companyId}/{branchId}/saveProduct")
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-product-create-compatibility",
            capability = "inventory.item.create",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public ResponseEntity<ProductOperationResponse> newProduct(@Valid @RequestBody Product newProProduct,
                                                               @PathVariable @Pattern(regexp = "\\d+", message = "branchId must be numeric") String branchId,
                                                               @PathVariable @Positive int companyId,
                                                               Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                Integer.parseInt(branchId),
                "inventory.item.create"
        );
        ProductOperationResponse response = productService.addProduct(newProProduct, branchId, companyId);
        log.debug("Created product payload for company {} branch {}", companyId, branchId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("{companyId}/{branchId}/quick-items")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "pos-sales",
            capability = "pos.sale.create",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public ResponseEntity<Product> savePosQuickItem(@Valid @RequestBody PosQuickItemRequest request,
                                                    @PathVariable @Positive int branchId,
                                                    @PathVariable @Positive int companyId,
                                                    Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "pos.sale.create"
        );
        Product quickItem = productService.savePosQuickItem(
                request.getName(),
                request.getPrice(),
                branchId,
                companyId
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(quickItem);
    }

    @PutMapping("{companyId}/{branchId}/editProduct")
    public ResponseEntity<ProductOperationResponse> editProduct(@Valid @RequestBody Product editProduct,
                                                                @PathVariable @Pattern(regexp = "\\d+", message = "branchId must be numeric") String branchId,
                                                                @PathVariable @Positive int companyId,
                                                                Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                Integer.parseInt(branchId),
                "inventory.item.edit"
        );
        ProductOperationResponse response = productService.editProduct(editProduct, branchId, companyId);
        return ResponseEntity.ok(response);
    }

    @PutMapping("{companyId}/{branchId}/{productId}/tracking")
    public ResponseEntity<Object> updateProductTracking(@Valid @RequestBody ProductTrackingTypeChangeRequest body,
                                                        @PathVariable @Positive int companyId,
                                                        @PathVariable @Positive int branchId,
                                                        @PathVariable @Positive int productId,
                                                        Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.edit"
        );
        body.setCompanyId(companyId);
        body.setBranchId(branchId);
        body.setProductId(productId);
        return ResponseEntity.ok(serializedInventoryService.updateProductTrackingType(body));
    }

    @GetMapping("{companyId}/{branchId}/{productId}/tracking")
    public ResponseEntity<Object> getProductTracking(@PathVariable @Positive int companyId,
                                                     @PathVariable @Positive int branchId,
                                                     @PathVariable @Positive int productId,
                                                     Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );
        return ResponseEntity.ok(serializedInventoryService.getProductTrackingMetadata(companyId, productId));
    }

    @GetMapping("/PN/{companyId}/{branchId}/{text}")
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-product-name-search",
            capability = "inventory.item.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public ResponseEntity<List<ProductUtilNames>> productNames(@PathVariable("companyId") @Positive int companyId,
                                                               @PathVariable("branchId") @Positive int branchId,
                                                               @PathVariable("text") String text,
                                                               Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );
        return ResponseEntity.ok(productService.getProductNames(text, branchId, companyId));
    }

    @GetMapping("{companyId}/{branchId}/templates")
    public ResponseEntity<Object> productTemplates(@PathVariable("companyId") @Positive int companyId,
                                                   @PathVariable("branchId") @Positive int branchId,
                                                   Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "inventory.item.read"
        );
        return ResponseEntity.ok(inventoryTemplateMetadataService.getTemplates(companyId));
    }

    private String buildExportFileName(ProductCatalogExportRequest request, String extension) {
        return "inventory-catalog-branch-" + request.getBranchId() + "." + extension;
    }
}
