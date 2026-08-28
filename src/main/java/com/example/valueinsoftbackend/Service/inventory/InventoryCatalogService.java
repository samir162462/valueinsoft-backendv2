package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryCatalog.InventoryCatalogRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogLifecycleRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogProductSaveRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class InventoryCatalogService {

    private static final Set<String> ITEM_TYPES = Set.of("PRODUCT", "SERVICE", "CONSUMABLE", "NON_STOCK");
    private static final Set<String> LIFECYCLE = Set.of("DRAFT", "ACTIVE", "DISCONTINUED", "ARCHIVED");
    private static final Set<String> COMPOSITION_TYPES = Set.of("STANDARD", "BUNDLE", "KIT", "COMPOSITE");
    private static final Set<String> USAGE_TYPES = Set.of("SALE", "PURCHASE", "BOTH");
    private static final Set<String> BARCODE_TYPES = Set.of("EAN13", "EAN8", "UPC", "CODE128", "QR", "INTERNAL");
    private static final Set<String> RELATION_TYPES = Set.of("SUBSTITUTE", "ALTERNATIVE");
    private static final Set<String> ATTACHMENT_TYPES = Set.of("IMAGE", "DOCUMENT", "CERTIFICATE");
    private static final Set<String> TRACKING_TYPES = Set.of("QUANTITY", "SERIAL", "IMEI", "BATCH");

    private final InventoryCatalogRepository repository;

    public InventoryCatalogService(InventoryCatalogRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> metadata(int companyId, int branchId) {
        return repository.metadata(companyId, branchId);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(int companyId, int branchId, long productId) {
        return repository.findById(companyId, branchId, productId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "INVENTORY_CATALOG_PRODUCT_NOT_FOUND",
                        "Catalog product was not found in this branch"
                ));
    }

    @Transactional
    public Map<String, Object> create(InventoryCatalogProductSaveRequest request,
                                      String actor,
                                      boolean allowCostChange) {
        if (!allowCostChange) {
            request.setBuyPrice(0);
            safe(request.getUnits()).forEach(unit -> unit.setPurchasePrice(null));
        }
        normalizeAndValidate(request, null, true);
        long brandId = repository.resolveBrand(request.getCompanyId(), request.getBrandId(), request.getBrandName());
        Long productId = repository.create(request.getCompanyId(), request, brandId, actor);
        if (productId == null) {
            throw new ApiException(HttpStatus.CONFLICT, "INVENTORY_CATALOG_CREATE_FAILED", "Catalog product could not be created");
        }
        repository.saveAggregate(request.getCompanyId(), request.getBranchId(), productId, request, actor);
        Map<String, Object> after = get(request.getCompanyId(), request.getBranchId(), productId);
        repository.audit(request.getCompanyId(), productId, "CREATE", actor, null, null, after);
        return after;
    }

    @Transactional
    public Map<String, Object> update(long productId,
                                      InventoryCatalogProductSaveRequest request,
                                      String actor,
                                      boolean allowCostChange) {
        Map<String, Object> before = get(request.getCompanyId(), request.getBranchId(), productId);
        if (!allowCostChange) {
            preserveRestrictedCosts(request, before);
        }
        normalizeAndValidate(request, productId, false);
        String currentLifecycle = String.valueOf(before.get("lifecycleStatus"));
        if (!currentLifecycle.equals(request.getLifecycleStatus())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVENTORY_CATALOG_LIFECYCLE_ENDPOINT_REQUIRED",
                    "Use the lifecycle action to change product status"
            );
        }
        long brandId = repository.resolveBrand(request.getCompanyId(), request.getBrandId(), request.getBrandName());
        Long updatedVersion = repository.update(request.getCompanyId(), productId, request, brandId, actor);
        if (updatedVersion == null) {
            throw versionConflict();
        }
        repository.saveAggregate(request.getCompanyId(), request.getBranchId(), productId, request, actor);
        Map<String, Object> after = get(request.getCompanyId(), request.getBranchId(), productId);
        repository.audit(request.getCompanyId(), productId, "UPDATE", actor, null, before, after);
        return after;
    }

    @Transactional
    public Map<String, Object> changeLifecycle(long productId,
                                               InventoryCatalogLifecycleRequest request,
                                               String actor) {
        String status = upper(request.getStatus());
        if (!LIFECYCLE.contains(status)) {
            bad("INVENTORY_CATALOG_LIFECYCLE_INVALID", "Unsupported lifecycle status");
        }
        Map<String, Object> before = get(request.getCompanyId(), request.getBranchId(), productId);
        String current = String.valueOf(before.get("lifecycleStatus"));
        if (current.equals(status)) {
            return before;
        }
        boolean force = Boolean.TRUE.equals(request.getForceWithStock());
        BigDecimal unresolvedStock = repository.unresolvedStock(request.getCompanyId(), productId);
        if ("ARCHIVED".equals(status) && unresolvedStock.signum() != 0 && !force) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "INVENTORY_CATALOG_ARCHIVE_STOCK_UNRESOLVED",
                    "Resolve on-hand and reserved stock before archiving, or use the explicit force workflow"
            );
        }
        if ("ARCHIVED".equals(status) && force && !hasText(request.getReason())) {
            bad("INVENTORY_CATALOG_ARCHIVE_REASON_REQUIRED", "A reason is required when archiving with unresolved stock");
        }
        Long updatedVersion = repository.updateLifecycle(
                request.getCompanyId(),
                productId,
                request.getExpectedVersion(),
                status,
                trimToNull(request.getReason()),
                "ARCHIVED".equals(status) && force,
                actor
        );
        if (updatedVersion == null) {
            throw versionConflict();
        }
        Map<String, Object> after = get(request.getCompanyId(), request.getBranchId(), productId);
        repository.audit(
                request.getCompanyId(),
                productId,
                "LIFECYCLE_" + status,
                actor,
                trimToNull(request.getReason()),
                before,
                after
        );
        return after;
    }

    void normalizeAndValidate(InventoryCatalogProductSaveRequest request, Long productId, boolean creating) {
        if (request == null) {
            bad("INVENTORY_CATALOG_REQUEST_REQUIRED", "Request body is required");
        }
        request.setItemType(upper(request.getItemType()));
        request.setLifecycleStatus(upper(request.getLifecycleStatus()));
        request.setCompositionType(upper(request.getCompositionType()));
        request.setTrackingType(upper(defaultValue(request.getTrackingType(), "QUANTITY")));
        request.setBaseUomCode(upper(defaultValue(request.getBaseUomCode(), "PCS")));
        request.setBusinessLineKey(upper(defaultValue(request.getBusinessLineKey(), "MOBILE")));
        request.setTemplateKey(defaultValue(request.getTemplateKey(), "mobile_device"));
        request.setSellPrice(zero(request.getSellPrice()));
        request.setLowestPrice(zero(request.getLowestPrice()));
        request.setBuyPrice(zero(request.getBuyPrice()));

        if (!hasText(request.getNameAr()) && !hasText(request.getNameEn())) {
            bad("INVENTORY_CATALOG_NAME_REQUIRED", "Arabic or English product name is required");
        }
        if (!ITEM_TYPES.contains(request.getItemType())) {
            bad("INVENTORY_CATALOG_ITEM_TYPE_INVALID", "Unsupported item type");
        }
        if (!LIFECYCLE.contains(request.getLifecycleStatus())) {
            bad("INVENTORY_CATALOG_LIFECYCLE_INVALID", "Unsupported lifecycle status");
        }
        if (creating && "ARCHIVED".equals(request.getLifecycleStatus())) {
            bad("INVENTORY_CATALOG_ARCHIVED_CREATE_INVALID", "A new product cannot be archived");
        }
        if (!COMPOSITION_TYPES.contains(request.getCompositionType())) {
            bad("INVENTORY_CATALOG_COMPOSITION_INVALID", "Unsupported composition type");
        }
        if (!TRACKING_TYPES.contains(request.getTrackingType())) {
            bad("INVENTORY_CATALOG_TRACKING_INVALID", "Unsupported inventory tracking type");
        }
        if (request.getBuyPrice() < 0 || request.getLowestPrice() < 0 || request.getSellPrice() < 0
                || request.getSellPrice() < request.getLowestPrice()
                || request.getLowestPrice() < request.getBuyPrice()) {
            bad("INVENTORY_CATALOG_PRICE_ORDER_INVALID", "Prices must satisfy sale price >= lowest price >= purchase price");
        }
        if (request.getExpectedVersion() == null && !creating) {
            bad("INVENTORY_CATALOG_VERSION_REQUIRED", "expectedVersion is required when updating a product");
        }
        if (Set.of("SERVICE", "NON_STOCK").contains(request.getItemType())) {
            request.setTrackInventory(false);
        } else if (request.getTrackInventory() == null) {
            request.setTrackInventory(true);
        }
        request.setSellable(Boolean.TRUE.equals(request.getSellable()));
        request.setPurchasable(Boolean.TRUE.equals(request.getPurchasable()));

        normalizeUnits(request);
        validateBarcodes(request);
        validateTags(request);
        validateAttachments(request);
        validateRelations(request, productId);
        validateComponents(request, productId);
        validateVariant(request, productId);
        validateRequiredAttributes(request);
        if (request.getAssortment() == null) {
            request.setAssortment(new InventoryCatalogProductSaveRequest.AssortmentInput());
        }
        if (request.getAssortment().getReorderLevel() != null
                && request.getAssortment().getReorderLevel().signum() < 0) {
            bad("INVENTORY_CATALOG_REORDER_INVALID", "Reorder level cannot be negative");
        }
    }

    private void normalizeUnits(InventoryCatalogProductSaveRequest request) {
        List<InventoryCatalogProductSaveRequest.UnitInput> units = request.getUnits();
        if (units == null) {
            units = new java.util.ArrayList<>();
            request.setUnits(units);
        }
        if (units.isEmpty()) {
            InventoryCatalogProductSaveRequest.UnitInput base = new InventoryCatalogProductSaveRequest.UnitInput();
            base.setUomCode(request.getBaseUomCode());
            base.setFactorToBase(BigDecimal.ONE);
            base.setDefaultSale(request.getSellable());
            base.setDefaultPurchase(request.getPurchasable());
            base.setSalePrice(BigDecimal.valueOf(request.getSellPrice()));
            base.setPurchasePrice(BigDecimal.valueOf(request.getBuyPrice()));
            units.add(base);
        }
        Map<String, String> dimensions = repository.uomDimensions(request.getCompanyId());
        String baseDimension = dimensions.get(request.getBaseUomCode());
        if (baseDimension == null) {
            bad("INVENTORY_CATALOG_BASE_UOM_INVALID", "Base unit does not exist");
        }
        Set<String> codes = new HashSet<>();
        int defaultSales = 0;
        int defaultPurchases = 0;
        boolean baseFound = false;
        for (InventoryCatalogProductSaveRequest.UnitInput unit : units) {
            unit.setUomCode(upper(unit.getUomCode()));
            unit.setUsageType(upper(defaultValue(unit.getUsageType(), "BOTH")));
            unit.setActive(unit.getActive() == null || unit.getActive());
            unit.setDefaultSale(Boolean.TRUE.equals(unit.getDefaultSale()));
            unit.setDefaultPurchase(Boolean.TRUE.equals(unit.getDefaultPurchase()));
            if (!USAGE_TYPES.contains(unit.getUsageType())) {
                bad("INVENTORY_CATALOG_UOM_USAGE_INVALID", "Unsupported unit usage");
            }
            if (unit.getDefaultSale() && "PURCHASE".equals(unit.getUsageType())
                    || unit.getDefaultPurchase() && "SALE".equals(unit.getUsageType())) {
                bad("INVENTORY_CATALOG_UOM_DEFAULT_USAGE_INVALID", "Default unit must support its sales or purchase role");
            }
            if (!codes.add(unit.getUomCode())) {
                bad("INVENTORY_CATALOG_UOM_DUPLICATE", "A unit can only be added once");
            }
            if (!baseDimension.equals(dimensions.get(unit.getUomCode()))) {
                bad("INVENTORY_CATALOG_UOM_DIMENSION_MISMATCH", "All product units must use the base unit dimension");
            }
            if (unit.getFactorToBase() == null || unit.getFactorToBase().signum() <= 0) {
                bad("INVENTORY_CATALOG_UOM_FACTOR_INVALID", "Unit conversion factor must be greater than zero");
            }
            if (request.getBaseUomCode().equals(unit.getUomCode())) {
                baseFound = true;
                if (unit.getFactorToBase().compareTo(BigDecimal.ONE) != 0) {
                    bad("INVENTORY_CATALOG_BASE_UOM_FACTOR_INVALID", "Base unit conversion factor must equal one");
                }
            }
            if (unit.getSalePrice() != null && unit.getSalePrice().signum() < 0
                    || unit.getPurchasePrice() != null && unit.getPurchasePrice().signum() < 0) {
                bad("INVENTORY_CATALOG_UOM_PRICE_INVALID", "Unit prices cannot be negative");
            }
            if (unit.getActive() && unit.getDefaultSale()) {
                defaultSales++;
            }
            if (unit.getActive() && unit.getDefaultPurchase()) {
                defaultPurchases++;
            }
        }
        if (!baseFound) {
            bad("INVENTORY_CATALOG_BASE_UOM_MISSING", "The base unit must be included in product units");
        }
        if (request.getSellable() && defaultSales != 1) {
            bad("INVENTORY_CATALOG_DEFAULT_SALE_UOM_INVALID", "Sellable products require exactly one default sales unit");
        }
        if (request.getPurchasable() && defaultPurchases != 1) {
            bad("INVENTORY_CATALOG_DEFAULT_PURCHASE_UOM_INVALID", "Purchasable products require exactly one default purchase unit");
        }
    }

    private void validateBarcodes(InventoryCatalogProductSaveRequest request) {
        Set<String> values = new HashSet<>();
        Set<String> productUoms = new HashSet<>();
        safe(request.getUnits()).forEach(unit -> productUoms.add(upper(unit.getUomCode())));
        int primaryCount = 0;
        for (InventoryCatalogProductSaveRequest.BarcodeInput barcode : safe(request.getBarcodes())) {
            barcode.setBarcode(trimToNull(barcode.getBarcode()));
            barcode.setBarcodeType(upper(defaultValue(barcode.getBarcodeType(), "INTERNAL")));
            barcode.setUomCode(hasText(barcode.getUomCode()) ? upper(barcode.getUomCode()) : request.getBaseUomCode());
            barcode.setPrimary(Boolean.TRUE.equals(barcode.getPrimary()));
            barcode.setActive(barcode.getActive() == null || barcode.getActive());
            if (barcode.getBarcode() == null || barcode.getBarcode().length() > 120) {
                bad("INVENTORY_CATALOG_BARCODE_INVALID", "Barcode is required and cannot exceed 120 characters");
            }
            if (!values.add(barcode.getBarcode())) {
                bad("INVENTORY_CATALOG_BARCODE_DUPLICATE", "Duplicate barcodes are not allowed");
            }
            if (!BARCODE_TYPES.contains(barcode.getBarcodeType())) {
                bad("INVENTORY_CATALOG_BARCODE_TYPE_INVALID", "Unsupported barcode type");
            }
            if (!productUoms.contains(barcode.getUomCode())) {
                bad("INVENTORY_CATALOG_BARCODE_UOM_INVALID", "Barcode package unit must be configured for the product");
            }
            if ("EAN13".equals(barcode.getBarcodeType()) && !barcode.getBarcode().matches("\\d{13}")
                    || "EAN8".equals(barcode.getBarcodeType()) && !barcode.getBarcode().matches("\\d{8}")
                    || "UPC".equals(barcode.getBarcodeType()) && !barcode.getBarcode().matches("\\d{12}")) {
                bad("INVENTORY_CATALOG_BARCODE_FORMAT_INVALID", "Barcode does not match the selected format");
            }
            if (barcode.getActive() && barcode.getPrimary()) {
                primaryCount++;
            }
        }
        if (primaryCount > 1) {
            bad("INVENTORY_CATALOG_PRIMARY_BARCODE_INVALID", "Only one primary barcode is allowed");
        }
    }

    private void validateTags(InventoryCatalogProductSaveRequest request) {
        Set<String> keys = new HashSet<>();
        for (InventoryCatalogProductSaveRequest.TagInput tag : safe(request.getTags())) {
            if (!hasText(tag.getKey())) {
                String name = hasText(tag.getNameEn()) ? tag.getNameEn() : tag.getNameAr();
                tag.setKey("tag_" + Integer.toUnsignedString(name.toLowerCase(Locale.ROOT).hashCode(), 36));
            }
            tag.setKey(tag.getKey().trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_"));
            if (!hasText(tag.getKey())) {
                String name = hasText(tag.getNameEn()) ? tag.getNameEn() : tag.getNameAr();
                tag.setKey("tag_" + Integer.toUnsignedString(name.toLowerCase(Locale.ROOT).hashCode(), 36));
            }
            if (!hasText(tag.getNameAr()) && !hasText(tag.getNameEn())) {
                bad("INVENTORY_CATALOG_TAG_NAME_REQUIRED", "Each tag requires an Arabic or English name");
            }
            if (!keys.add(tag.getKey())) {
                bad("INVENTORY_CATALOG_TAG_DUPLICATE", "Duplicate tags are not allowed");
            }
        }
    }

    private void validateAttachments(InventoryCatalogProductSaveRequest request) {
        int primaryImages = 0;
        for (InventoryCatalogProductSaveRequest.AttachmentInput attachment : safe(request.getAttachments())) {
            attachment.setType(upper(defaultValue(attachment.getType(), "DOCUMENT")));
            attachment.setPrimary(Boolean.TRUE.equals(attachment.getPrimary()));
            attachment.setSortOrder(attachment.getSortOrder() == null ? 0 : attachment.getSortOrder());
            if (!ATTACHMENT_TYPES.contains(attachment.getType())) {
                bad("INVENTORY_CATALOG_ATTACHMENT_TYPE_INVALID", "Unsupported attachment type");
            }
            if (!hasText(attachment.getFileName()) || !hasText(attachment.getFileUrl())) {
                bad("INVENTORY_CATALOG_ATTACHMENT_REQUIRED", "Attachment file name and URL are required");
            }
            if ("IMAGE".equals(attachment.getType()) && attachment.getPrimary()) {
                primaryImages++;
            }
        }
        if (primaryImages > 1) {
            bad("INVENTORY_CATALOG_PRIMARY_IMAGE_INVALID", "Only one primary product image is allowed");
        }
    }

    private void validateRelations(InventoryCatalogProductSaveRequest request, Long productId) {
        Set<String> keys = new HashSet<>();
        for (InventoryCatalogProductSaveRequest.RelationInput relation : safe(request.getRelations())) {
            relation.setType(upper(defaultValue(relation.getType(), "ALTERNATIVE")));
            relation.setPriority(relation.getPriority() == null ? 0 : relation.getPriority());
            if (!RELATION_TYPES.contains(relation.getType()) || relation.getRelatedProductId() == null) {
                bad("INVENTORY_CATALOG_RELATION_INVALID", "Related product and relation type are required");
            }
            if (productId != null && productId.equals(relation.getRelatedProductId())) {
                bad("INVENTORY_CATALOG_RELATION_SELF_INVALID", "A product cannot relate to itself");
            }
            if (!keys.add(relation.getType() + ":" + relation.getRelatedProductId())) {
                bad("INVENTORY_CATALOG_RELATION_DUPLICATE", "Duplicate product relations are not allowed");
            }
        }
    }

    private void validateComponents(InventoryCatalogProductSaveRequest request, Long productId) {
        Set<Long> components = new HashSet<>();
        for (InventoryCatalogProductSaveRequest.ComponentInput component : safe(request.getComponents())) {
            component.setOptional(Boolean.TRUE.equals(component.getOptional()));
            component.setSortOrder(component.getSortOrder() == null ? 0 : component.getSortOrder());
            if (component.getComponentProductId() == null || component.getQuantity() == null
                    || component.getQuantity().signum() <= 0) {
                bad("INVENTORY_CATALOG_COMPONENT_INVALID", "Components require a product and positive quantity");
            }
            if (productId != null && productId.equals(component.getComponentProductId())) {
                bad("INVENTORY_CATALOG_COMPONENT_SELF_INVALID", "A product cannot contain itself");
            }
            if (!components.add(component.getComponentProductId())) {
                bad("INVENTORY_CATALOG_COMPONENT_DUPLICATE", "Duplicate components are not allowed");
            }
        }
        if ("STANDARD".equals(request.getCompositionType()) && !safe(request.getComponents()).isEmpty()) {
            bad("INVENTORY_CATALOG_STANDARD_COMPONENT_INVALID", "Standard products cannot contain components");
        }
        if (!"STANDARD".equals(request.getCompositionType()) && safe(request.getComponents()).isEmpty()) {
            bad("INVENTORY_CATALOG_COMPONENT_REQUIRED", "Bundles, kits, and composites require at least one component");
        }
    }

    private void validateVariant(InventoryCatalogProductSaveRequest request, Long productId) {
        if (productId != null && productId.equals(request.getVariantParentProductId())) {
            bad("INVENTORY_CATALOG_VARIANT_SELF_INVALID", "A product cannot be its own variant parent");
        }
        if (request.getVariantAttributes() == null) {
            request.setVariantAttributes(new LinkedHashMap<>());
        }
        if (request.getCustomFields() == null) {
            request.setCustomFields(new LinkedHashMap<>());
        }
        if (request.getAttributes() == null) {
            request.setAttributes(new LinkedHashMap<>());
        }
    }

    private void validateRequiredAttributes(InventoryCatalogProductSaveRequest request) {
        List<String> requiredKeys = repository.requiredAttributeKeys(
                request.getCompanyId(),
                request.getTemplateKey()
        );
        if (requiredKeys == null) {
            return;
        }
        for (String key : requiredKeys) {
            Object value = request.getAttributes().get(key);
            if (value == null || value instanceof String text && text.isBlank()) {
                bad("INVENTORY_CATALOG_ATTRIBUTE_REQUIRED", "Required template attribute is missing: " + key);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void preserveRestrictedCosts(InventoryCatalogProductSaveRequest request,
                                         Map<String, Object> before) {
        Object buyPrice = before.get("buyPrice");
        request.setBuyPrice(buyPrice instanceof Number number ? number.intValue() : 0);
        Map<String, BigDecimal> existingPurchasePrices = new LinkedHashMap<>();
        Object existingUnits = before.get("units");
        if (existingUnits instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map && map.get("uomCode") != null) {
                    Object price = map.get("purchasePrice");
                    existingPurchasePrices.put(
                            upper(String.valueOf(map.get("uomCode"))),
                            price instanceof BigDecimal decimal
                                    ? decimal
                                    : price instanceof Number number
                                    ? BigDecimal.valueOf(number.doubleValue())
                                    : null
                    );
                }
            }
        }
        safe(request.getUnits()).forEach(unit ->
                unit.setPurchasePrice(existingPurchasePrices.get(upper(unit.getUomCode()))));
    }

    private static ApiException versionConflict() {
        return new ApiException(
                HttpStatus.CONFLICT,
                "INVENTORY_CATALOG_VERSION_CONFLICT",
                "Product changed since it was loaded; reload and retry"
        );
    }

    private static void bad(String code, String message) {
        throw new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    private static String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String defaultValue(String value, String fallback) {
        return hasText(value) ? value.trim() : fallback;
    }

    private static String trimToNull(String value) {
        return hasText(value) ? value.trim() : null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static int zero(Integer value) {
        return value == null ? 0 : value;
    }

    private static <T> List<T> safe(List<T> value) {
        return value == null ? List.of() : value;
    }
}
