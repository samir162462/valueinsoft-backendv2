package com.example.valueinsoftbackend.Service.product;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosProductCommandRepository;
import com.example.valueinsoftbackend.DatabaseRequests.InventoryImport.ProductImportRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Configuration.BusinessPackageConfig;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmRequest;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportStagedRow;
import com.example.valueinsoftbackend.Model.Inventory.TrackingType;
import com.example.valueinsoftbackend.Model.Product;
import com.example.valueinsoftbackend.Model.Request.Inventory.SerializedUnitInput;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptDetailsRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptOperationMode;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptRequest;
import com.example.valueinsoftbackend.Service.inventory.InventoryProductReceiptService;
import com.example.valueinsoftbackend.Service.BusinessPackageCatalogService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class ProductImportConfirmService {

    private static final Logger log = LoggerFactory.getLogger(ProductImportConfirmService.class);
    private static final int STANDARD_PAGE_SIZE = 500;
    private static final int SERIALIZED_GROUP_PAGE_SIZE = 250;
    private static final int MAX_SERIALIZED_GROUP_SIZE = 500;
    private static final Duration STALE_IMPORT_RETRY_DELAY = Duration.ofMinutes(5);

    private final ProductImportRepository importRepository;
    private final DbPosProductCommandRepository productCommandRepository;
    private final AuthorizationService authorizationService;
    private final ProductImportAuditService auditService;
    private final InventoryProductReceiptService receiptService;
    private final BusinessPackageCatalogService businessPackageCatalogService;
    private final TransactionTemplate transactionTemplate;

    public ProductImportConfirmService(ProductImportRepository importRepository,
                                       DbPosProductCommandRepository productCommandRepository,
                                       AuthorizationService authorizationService,
                                       ProductImportAuditService auditService,
                                       InventoryProductReceiptService receiptService,
                                       BusinessPackageCatalogService businessPackageCatalogService,
                                       PlatformTransactionManager transactionManager) {
        this.importRepository = importRepository;
        this.productCommandRepository = productCommandRepository;
        this.authorizationService = authorizationService;
        this.auditService = auditService;
        this.receiptService = receiptService;
        this.businessPackageCatalogService = businessPackageCatalogService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public ProductImportConfirmResponse confirm(String principalName, int companyId, int branchId, long batchId,
                                                ProductImportConfirmRequest confirmRequest) {
        PaymentSettings payment = resolvePaymentSettings(confirmRequest);
        long startedAt = System.nanoTime();
        BatchSnapshot batch = transactionTemplate.execute(status -> {
            Map<String, Object> lockedBatch = importRepository.findBatchForUpdate(companyId, batchId);
            if (lockedBatch == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "IMPORT_BATCH_NOT_FOUND", "Import batch was not found");
            }
            BatchSnapshot snapshot = BatchSnapshot.from(lockedBatch);
            if (snapshot.branchId() != branchId) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_BATCH_BRANCH_MISMATCH", "Import batch does not belong to the selected branch");
            }
            boolean resumableImport = "IMPORTING".equals(snapshot.status())
                    && snapshot.confirmedAt() != null
                    && snapshot.confirmedAt().plus(STALE_IMPORT_RETRY_DELAY).isBefore(Instant.now());
            if (!List.of("VALIDATED", "VALIDATED_WITH_ERRORS").contains(snapshot.status()) && !resumableImport) {
                if ("IMPORTING".equals(snapshot.status())) {
                    throw new ApiException(HttpStatus.CONFLICT, "IMPORT_BATCH_IN_PROGRESS",
                            "Import confirmation is already running; retry after five minutes only if it was interrupted");
                }
                throw new ApiException(HttpStatus.CONFLICT, "IMPORT_BATCH_NOT_READY", "Import batch must be validated before confirmation");
            }
            if (resumableImport && snapshot.confirmPaymentOption() != null
                    && (!snapshot.confirmPaymentOption().equals(payment.option())
                    || !java.util.Objects.equals(snapshot.confirmPaymentMethod(), payment.method()))) {
                throw new ApiException(HttpStatus.CONFLICT, "IMPORT_CONFIRM_SETTINGS_MISMATCH",
                        "Retry confirmation must use the original payment settings");
            }
            assertModeCapability(principalName, companyId, branchId, snapshot.mode());
            int largestSerializedGroup = importRepository.maxEligibleSerializedGroupSize(companyId, batchId);
            if (largestSerializedGroup > MAX_SERIALIZED_GROUP_SIZE) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_SERIALIZED_GROUP_TOO_LARGE",
                        "A serialized product group exceeds the 500-unit confirmation limit");
            }
            importRepository.markBatchImporting(
                    companyId, batchId, principalName, payment.option(), payment.method());
            auditService.logEvent(
                    companyId,
                    branchId,
                    batchId,
                    "PRODUCT_IMPORT_CONFIRM_STARTED",
                    "Product import confirmation started",
                    principalName,
                    Map.of("mode", snapshot.mode(), "resumed", resumableImport));
            return snapshot;
        });

        ProductImportRepository.ImportProgressSnapshot initialProgress =
                importRepository.importProgressSnapshot(companyId, batchId);
        int eligibleRows = initialProgress.eligibleRows();
        int skippedRows = initialProgress.skippedRows();
        Map<String, Integer> supplierIds = importRepository.supplierIdsByName(companyId, branchId);
        ImportDefaults importDefaults = resolveImportDefaults(companyId);

        int insertedRows = initialProgress.insertedRows();
        int updatedRows = initialProgress.updatedRows();
        int failedRows = initialProgress.failedRows();
        int receivedUnits = 0;
        int serializedProductsCreated = 0;
        int serializedProductsReceived = 0;
        int afterStandardRowNumber = 0;
        while (true) {
            List<ProductImportStagedRow> page = importRepository.eligibleStandardRowsAfter(
                    companyId, batchId, afterStandardRowNumber, STANDARD_PAGE_SIZE);
            if (page.isEmpty()) {
                break;
            }
            for (ProductImportStagedRow row : page) {
                try {
                    if ("UPDATE".equals(row.action())) {
                        Long productId = transactionTemplate.execute(status -> {
                            if (row.existingProductId() == null || row.existingProductId() <= 0) {
                                throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_UPDATE_PRODUCT_REQUIRED", "Update row has no matched product id");
                            }
                            Product product = toProduct(row.data(), supplierIds, importDefaults);
                            product.setProductId(row.existingProductId().intValue());
                            productCommandRepository.updateProductMetadata(product, String.valueOf(branchId), companyId);
                            importRepository.markRowUpdated(companyId, row.rowId(), row.existingProductId());
                            return row.existingProductId();
                        });
                        if (productId != null && productId > 0) {
                            updatedRows++;
                        }
                    } else {
                        Long productId = transactionTemplate.execute(status -> {
                            long createdProductId = productCommandRepository.addProduct(
                                    toProduct(row.data(), supplierIds, importDefaults),
                                    String.valueOf(branchId),
                                    companyId);
                            importRepository.markRowImported(companyId, row.rowId(), createdProductId);
                            return createdProductId;
                        });
                        if (productId != null && productId > 0) {
                            insertedRows++;
                        }
                    }
                } catch (Exception ex) {
                    failedRows++;
                    String message = safeMessage(ex);
                    transactionTemplate.executeWithoutResult(status -> importRepository.markRowImportFailed(
                            companyId, branchId, batchId, row.rowId(), row.rowNumber(),
                            "IMPORT_ROW_FAILED", message));
                }
            }
            afterStandardRowNumber = page.getLast().rowNumber();
        }

        int afterSerializedRowNumber = 0;
        while (true) {
            List<ProductImportRepository.SerializedGroupCursor> groups =
                    importRepository.eligibleSerializedGroupsAfterRowNumber(
                            companyId, batchId, afterSerializedRowNumber, SERIALIZED_GROUP_PAGE_SIZE);
            if (groups.isEmpty()) {
                break;
            }
            for (ProductImportRepository.SerializedGroupCursor groupCursor : groups) {
                List<ProductImportStagedRow> group = importRepository.eligibleSerializedRowsByGroup(
                        companyId, batchId, groupCursor.groupKey(), MAX_SERIALIZED_GROUP_SIZE + 1);
                if (group.size() > MAX_SERIALIZED_GROUP_SIZE) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_SERIALIZED_GROUP_TOO_LARGE",
                            "A serialized product group exceeds the 500-unit confirmation limit");
                }
                try {
                    SerializedGroupResult result = importSerializedGroup(
                            principalName, companyId, branchId, batchId, groupCursor.groupKey(),
                            group, supplierIds, payment, importDefaults);
                    insertedRows += group.size();
                    receivedUnits += group.size();
                    if (result.productCreated()) {
                        serializedProductsCreated++;
                    } else {
                        serializedProductsReceived++;
                    }
                    transactionTemplate.executeWithoutResult(status -> {
                        for (ProductImportStagedRow row : group) {
                            importRepository.markRowImported(companyId, row.rowId(), result.productId());
                        }
                    });
                } catch (Exception ex) {
                    failedRows += group.size();
                    String message = safeMessage(ex);
                    transactionTemplate.executeWithoutResult(status -> {
                        for (ProductImportStagedRow row : group) {
                            importRepository.markRowImportFailed(
                                    companyId, branchId, batchId, row.rowId(), row.rowNumber(),
                                    "IMPORT_GROUP_FAILED", message);
                        }
                    });
                }
                afterSerializedRowNumber = groupCursor.firstRowNumber();
            }
        }

        int finalInsertedRows = insertedRows;
        int finalUpdatedRows = updatedRows;
        int finalFailedRows = failedRows;
        transactionTemplate.executeWithoutResult(status ->
                importRepository.finalizeImportBatch(companyId, batchId, finalInsertedRows, finalUpdatedRows, skippedRows, finalFailedRows));

        List<String> messages = new ArrayList<>();
        messages.add(insertedRows + " products imported.");
        if (receivedUnits > 0) {
            messages.add(receivedUnits + " serialized units received into "
                    + (serializedProductsCreated + serializedProductsReceived) + " products ("
                    + serializedProductsCreated + " created, " + serializedProductsReceived + " existing) with "
                    + payment.option() + " payment.");
        }
        if (updatedRows > 0) {
            messages.add(updatedRows + " products updated.");
        }
        if (skippedRows > 0) {
            messages.add(skippedRows + " invalid or duplicate rows were skipped.");
        }
        if (failedRows > 0) {
            messages.add(failedRows + " rows failed during product creation.");
        }

        String finalStatus = failedRows > 0 ? "IMPORTED_WITH_ERRORS" : "IMPORTED";
        auditService.logEvent(
                companyId,
                branchId,
                batchId,
                "PRODUCT_IMPORT_CONFIRMED",
                "Product import confirmation completed",
                principalName,
                Map.of(
                        "mode", batch.mode(),
                        "eligibleRows", eligibleRows,
                        "insertedRows", insertedRows,
                        "updatedRows", updatedRows,
                        "skippedRows", skippedRows,
                        "failedRows", failedRows,
                        "receivedUnits", receivedUnits,
                        "paymentOption", payment.option(),
                        "status", finalStatus));
        log.info("Product import confirm completed: companyId={}, branchId={}, batchId={}, eligible={}, inserted={}, updated={}, skipped={}, failed={}, durationMs={}",
                companyId,
                branchId,
                batchId,
                eligibleRows,
                insertedRows,
                updatedRows,
                skippedRows,
                failedRows,
                (System.nanoTime() - startedAt) / 1_000_000L);

        return new ProductImportConfirmResponse(
                batchId,
                finalStatus,
                eligibleRows,
                insertedRows,
                updatedRows,
                skippedRows,
                failedRows,
                failedRows == 0,
                messages
        );
    }

    /**
     * Receives one serialized product group through the same pipeline as the
     * single Add Product flow: resolve or create the product, then call the
     * product receipt service with one serialized unit per CSV row. The receipt
     * runs in its own transaction with a deterministic idempotency key derived
     * from the batch and group so a crashed confirm can never double-receive.
     */
    private SerializedGroupResult importSerializedGroup(String principalName,
                                                        int companyId,
                                                        int branchId,
                                                        long batchId,
                                                        String groupKey,
                                                        List<ProductImportStagedRow> group,
                                                        Map<String, Integer> supplierIds,
                                                        PaymentSettings payment,
                                                        ImportDefaults importDefaults) {
        ProductImportStagedRow first = group.get(0);
        Map<String, String> data = first.data();

        int supplierId = supplierIds.getOrDefault(normalize(data.get("supplier_name")), 0);
        if (supplierId <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_SUPPLIER_REQUIRED",
                    "Supplier was not found for serialized group: " + data.get("supplier_name"));
        }

        Long existingProductId = null;
        for (ProductImportStagedRow row : group) {
            if (row.existingProductId() != null && row.existingProductId() > 0) {
                existingProductId = row.existingProductId();
                break;
            }
        }
        boolean productCreated = false;
        Long productId = existingProductId;
        if (productId == null) {
            // Crash resilience: a previous partially-failed confirm may already
            // have created this product. Reuse it instead of duplicating.
            Map<String, Long> byBarcode = importRepository.existingProductsByBarcode(
                    companyId, List.of(normalize(data.get("barcode"))));
            productId = byBarcode.get(normalize(data.get("barcode")));
        }
        if (productId == null) {
            productId = transactionTemplate.execute(status ->
                    productCommandRepository.addProduct(toProduct(data, supplierIds, importDefaults), String.valueOf(branchId), companyId));
            productCreated = true;
        }
        if (productId == null || productId <= 0) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "IMPORT_GROUP_PRODUCT_UNRESOLVED",
                    "Product could not be resolved for serialized group");
        }

        boolean imeiTracking = "IMEI".equals(data.get("_tracking_type"));
        List<SerializedUnitInput> units = new ArrayList<>(group.size());
        for (ProductImportStagedRow row : group) {
            String identifier = row.data().getOrDefault("_unit_identifier", "").trim();
            SerializedUnitInput unit = new SerializedUnitInput();
            if (imeiTracking) {
                unit.setImei(identifier);
            } else {
                unit.setSerialNumber(identifier);
            }
            units.add(unit);
        }

        BigDecimal unitCost = parseUnitCost(data);
        BigDecimal totalCost = unitCost.setScale(4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(group.size()))
                .setScale(4, RoundingMode.HALF_UP);

        ProductReceiptDetailsRequest receipt = new ProductReceiptDetailsRequest();
        receipt.setSupplierId(supplierId);
        receipt.setQuantity(group.size());
        receipt.setUnitCost(unitCost);
        receipt.setConditionCode("USED".equals(normalize(data.get("product_state"))) ? "USED" : "NEW");
        receipt.setPaymentOption(payment.option());
        receipt.setPaymentMethod("FULL".equals(payment.option()) ? payment.method() : null);
        receipt.setPaidAmount("FULL".equals(payment.option()) ? totalCost : BigDecimal.ZERO);
        receipt.setNotes("Bulk product import batch " + batchId);

        ProductReceiptRequest request = new ProductReceiptRequest();
        request.setCompanyId(companyId);
        request.setBranchId(branchId);
        request.setOperationMode(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT);
        request.setExistingProductId(productId);
        request.setReceipt(receipt);
        request.setSerializedUnits(units);
        request.setIdempotencyKey(buildGroupIdempotencyKey(batchId, groupKey));

        receiptService.receiveProduct(principalName, request);
        return new SerializedGroupResult(productId, productCreated);
    }

    private BigDecimal parseUnitCost(Map<String, String> data) {
        String raw = data.getOrDefault("_unit_cost", "");
        if (raw == null || raw.isBlank()) {
            raw = data.getOrDefault("purchase_price", "");
        }
        try {
            BigDecimal parsed = new BigDecimal(raw.trim());
            if (parsed.compareTo(BigDecimal.ZERO) < 0) {
                throw new NumberFormatException("negative");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_UNIT_COST_INVALID",
                    "unit_cost/purchase_price must be a non-negative number");
        }
    }

    private String buildGroupIdempotencyKey(long batchId, String groupKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(groupKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte value : hashed) {
                hex.append(String.format("%02x", value));
            }
            return "bulk-import:" + batchId + ":" + hex.substring(0, 40);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "IMPORT_IDEMPOTENCY_KEY_FAILED",
                    "Could not derive idempotency key for import group");
        }
    }

    private PaymentSettings resolvePaymentSettings(ProductImportConfirmRequest confirmRequest) {
        String option = confirmRequest == null ? null : confirmRequest.getPaymentOption();
        String normalizedOption = option == null || option.isBlank() ? "LATER" : option.trim().toUpperCase(Locale.ROOT);
        if (!"FULL".equals(normalizedOption) && !"LATER".equals(normalizedOption)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_PAYMENT_OPTION_INVALID",
                    "paymentOption must be FULL or LATER");
        }
        String method = confirmRequest == null ? null : confirmRequest.getPaymentMethod();
        String normalizedMethod = method == null || method.isBlank() ? null : method.trim();
        if ("FULL".equals(normalizedOption) && normalizedMethod == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_PAYMENT_METHOD_REQUIRED",
                    "paymentMethod is required when paying in full");
        }
        return new PaymentSettings(normalizedOption, normalizedMethod);
    }

    private record PaymentSettings(String option, String method) {
    }

    private record SerializedGroupResult(long productId, boolean productCreated) {
    }

    private record ImportDefaults(String businessLineKey, String templateKey) {
    }

    private ImportDefaults resolveImportDefaults(int companyId) {
        BusinessPackageConfig businessPackage = businessPackageCatalogService.getAssignedBusinessPackageForTenant(companyId);
        String businessLineKey = defaultValue(businessPackage.getBusinessLineKey(), "MOBILE");
        return new ImportDefaults(
                businessLineKey,
                "AUTO".equals(businessLineKey) ? "auto_part" : "mobile_device"
        );
    }

    private Product toProduct(Map<String, String> data,
                              Map<String, Integer> supplierIds,
                              ImportDefaults importDefaults) {
        Product product = new Product();
        product.setProductName(required(data, "product_name"));
        product.setSerial(required(data, "barcode"));
        product.setMajor(required(data, "category"));
        product.setType(defaultValue(data.get("subcategory"), "General"));
        product.setCompanyName(defaultValue(data.get("brand"), product.getMajor()));
        applyUnitCodeAndTracking(product, data);
        product.setBPrice(toInteger(data.get("purchase_price"), "purchase_price"));
        product.setRPrice(toInteger(data.get("selling_price"), "selling_price"));
        product.setLPrice(toInteger(defaultValue(data.get("wholesale_price"), data.get("purchase_price")), "wholesale_price"));
        product.setQuantity(toInteger(data.get("opening_stock_quantity"), "opening_stock_quantity"));
        product.setDesc(blankToNull(data.get("description")));
        product.setImage(blankToNull(data.get("image_url")));
        product.setPState(normalizeProductState(data.get("product_state")));
        product.setBusinessLineKey(defaultValue(data.get("business_line_key"), importDefaults.businessLineKey()));
        product.setTemplateKey(defaultValue(data.get("template_key"), importDefaults.templateKey()));
        product.setPricingPolicyCode(defaultValue(data.get("pricing_policy_code"), "FIXED_RETAIL"));
        product.setSupplierId(resolveSupplierId(data, supplierIds));
        product.setOnlineImageUrl(blankToNull(data.get("image_url")));
        product.setOnlineDescription(blankToNull(data.get("description")));
        product.setOnlineActive(toBoolean(data.get("active"), true));
        return product;
    }

    /**
     * unit_code carrying a tracking type (IMEI / SERIAL) is a common CSV mistake:
     * store base UOM PCS and apply the intended serialized tracking instead of
     * persisting a wrong unit code. serial_required=true also enables SERIAL tracking.
     */
    private void applyUnitCodeAndTracking(Product product, Map<String, String> data) {
        String normalizedUnitCode = normalize(data.get("unit_code"));
        switch (normalizedUnitCode) {
            case "IMEI" -> {
                product.setBaseUomCode("PCS");
                product.setTrackingType(TrackingType.IMEI);
            }
            case "SERIAL" -> {
                product.setBaseUomCode("PCS");
                product.setTrackingType(TrackingType.SERIAL);
            }
            default -> {
                product.setBaseUomCode(defaultValue(data.get("unit_code"), "PCS"));
                product.setTrackingType(toBoolean(data.get("serial_required"), false)
                        ? TrackingType.SERIAL
                        : TrackingType.QUANTITY);
            }
        }
    }

    private int resolveSupplierId(Map<String, String> data, Map<String, Integer> supplierIds) {
        String supplierName = data.get("supplier_name");
        if (supplierName == null || supplierName.isBlank()) {
            return 0;
        }
        return supplierIds.getOrDefault(normalize(supplierName), 0);
    }

    private String normalizeProductState(String value) {
        if (value == null || value.isBlank()) {
            return "New";
        }
        return "USED".equals(normalize(value)) ? "Used" : "New";
    }

    private boolean toBoolean(String value, boolean defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        return switch (normalize(value)) {
            case "TRUE", "YES", "1" -> true;
            case "FALSE", "NO", "0" -> false;
            default -> defaultValue;
        };
    }

    private int toInteger(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_VALUE_REQUIRED", fieldName + " is required");
        }
        try {
            return new BigDecimal(value.trim()).intValueExact();
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_INTEGER_INVALID", fieldName + " must be an integer-compatible number");
        }
    }

    private String required(Map<String, String> data, String fieldName) {
        String value = data.get(fieldName);
        if (value == null || value.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_VALUE_REQUIRED", fieldName + " is required");
        }
        return value.trim();
    }

    private String defaultValue(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private String safeMessage(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return "Product import row failed";
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }

    private void assertModeCapability(String principalName, int companyId, int branchId, String mode) {
        switch (mode) {
            case "ADD_ONLY" -> authorizationService.assertAuthenticatedCapability(principalName, companyId, branchId, "inventory.item.create");
            case "UPDATE_ONLY" -> authorizationService.assertAuthenticatedCapability(principalName, companyId, branchId, "inventory.item.edit");
            case "UPSERT" -> {
                authorizationService.assertAuthenticatedCapability(principalName, companyId, branchId, "inventory.item.create");
                authorizationService.assertAuthenticatedCapability(principalName, companyId, branchId, "inventory.item.edit");
            }
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_MODE_INVALID", "Unsupported import mode");
        }
    }

    private record BatchSnapshot(long branchId, String mode, String status,
                                 String confirmedBy, Instant confirmedAt,
                                 String confirmPaymentOption, String confirmPaymentMethod) {
        static BatchSnapshot from(Map<String, Object> row) {
            Object confirmedAt = row.get("confirmed_at");
            return new BatchSnapshot(
                    ((Number) row.get("branch_id")).longValue(),
                    String.valueOf(row.get("mode")),
                    String.valueOf(row.get("status")),
                    row.get("confirmed_by") == null ? null : String.valueOf(row.get("confirmed_by")),
                    confirmedAt instanceof Timestamp timestamp ? timestamp.toInstant() : null,
                    row.get("confirm_payment_option") == null
                            ? null : String.valueOf(row.get("confirm_payment_option")),
                    row.get("confirm_payment_method") == null
                            ? null : String.valueOf(row.get("confirm_payment_method"))
            );
        }
    }
}
