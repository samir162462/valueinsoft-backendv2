package com.example.valueinsoftbackend.DatabaseRequests.InventoryCatalog;

import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogProductSaveRequest;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.postgresql.util.PGobject;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class InventoryCatalogRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public InventoryCatalogRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> metadata(int companyId, int branchId) {
        String brandTable = TenantSqlIdentifiers.inventoryBrandTable(companyId);
        String tagTable = TenantSqlIdentifiers.inventoryTagTable(companyId);
        String uomTable = TenantSqlIdentifiers.inventoryUomUnitTable(companyId);
        String templateTable = TenantSqlIdentifiers.inventoryProductTemplateTable(companyId);
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);
        String branchProductTable = TenantSqlIdentifiers.inventoryBranchProductTable(companyId);
        String attributeTable = TenantSqlIdentifiers.inventoryAttributeDefinitionTable(companyId);
        String templateAttributeTable = TenantSqlIdentifiers.inventoryTemplateAttributeTable(companyId);
        MapSqlParameterSource params = new MapSqlParameterSource("branchId", branchId).addValue("tenantId", companyId);
        String branchActivityFilter = """
                AND (NOT EXISTS(SELECT 1 FROM public.catalog_activity_profile WHERE tenant_id=:tenantId)
                    OR business_line_key IN (SELECT activity_key FROM public.catalog_branch_activity
                                             WHERE tenant_id=:tenantId AND branch_id=:branchId)
                    OR (NOT EXISTS(SELECT 1 FROM public.catalog_branch_activity WHERE tenant_id=:tenantId AND branch_id=:branchId)
                        AND business_line_key IN (SELECT activity_key FROM public.catalog_company_activity WHERE tenant_id=:tenantId)))
                """;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("businessLines", jdbc.queryForList(
                "SELECT business_line_key AS \"businessLineKey\", display_name AS \"displayName\" " +
                        "FROM public.inventory_business_line WHERE is_active ORDER BY display_name", params));
        result.put("brands", jdbc.queryForList(
                "SELECT brand_id AS \"brandId\", brand_key AS \"key\", name_ar AS \"nameAr\", " +
                        "name_en AS \"nameEn\", logo_url AS \"logoUrl\" FROM " + brandTable +
                        " WHERE is_active ORDER BY COALESCE(name_en, name_ar)", params));
        result.put("tags", jdbc.queryForList(
                "SELECT tag_id AS \"tagId\", tag_key AS \"key\", name_ar AS \"nameAr\", " +
                        "name_en AS \"nameEn\", color FROM " + tagTable +
                        " WHERE is_active ORDER BY COALESCE(name_en, name_ar)", params));
        result.put("units", jdbc.queryForList(
                "SELECT uom_code AS \"uomCode\", display_name AS \"displayName\", " +
                        "dimension_key AS \"dimensionKey\", precision_scale AS \"precisionScale\" " +
                        "FROM " + uomTable + " ORDER BY dimension_key, display_name", params));
        result.put("templates", jdbc.queryForList(
                "SELECT template_id AS \"templateId\", business_line_key AS \"businessLineKey\", " +
                        "template_key AS \"templateKey\", display_name AS \"displayName\", " +
                        "supports_serial AS \"supportsSerial\", supports_batch AS \"supportsBatch\", " +
                        "supports_expiry AS \"supportsExpiry\", supports_weight AS \"supportsWeight\" " +
                        "FROM " + templateTable + " WHERE is_active " + branchActivityFilter + " ORDER BY business_line_key, display_name", params));
        result.put("attributeDefinitions", normalizeList(jdbc.queryForList(
                "SELECT template.template_key AS \"templateKey\", definition.attribute_key AS \"attributeKey\", " +
                        "definition.display_name AS \"displayName\", definition.data_type AS \"dataType\", " +
                        "(binding.is_required OR definition.is_required) AS required, definition.field_schema AS \"fieldSchema\", " +
                        "binding.group_key AS \"groupKey\", binding.display_order AS \"displayOrder\" " +
                        "FROM " + templateAttributeTable + " binding " +
                        "JOIN " + templateTable + " template ON template.template_id=binding.template_id " +
                        "JOIN " + attributeTable + " definition ON definition.attribute_id=binding.attribute_id " +
                        "WHERE template.is_active ORDER BY template.template_key,binding.display_order,definition.display_name",
                params)));
        result.put("classifications", jdbc.queryForList(
                "SELECT DISTINCT group_key AS \"groupKey\",category_key AS \"categoryKey\",subcategory_key AS \"subcategoryKey\"," +
                        "group_name AS \"groupName\",category_name AS \"categoryName\",subcategory_name AS \"subcategoryName\" " +
                        "FROM " + branchProductTable + " WHERE branch_id=:branchId AND " +
                        "(group_key IS NOT NULL OR category_key IS NOT NULL OR subcategory_key IS NOT NULL) " +
                        "AND COALESCE(category_key,'') NOT LIKE 'sc-%' " +
                        "ORDER BY group_name,category_name,subcategory_name", params));
        @SuppressWarnings("unchecked")
        var classifications = new ArrayList<>((List<Map<String, Object>>) result.get("classifications"));
        classifications.addAll(jdbc.queryForList("""
                WITH RECURSIVE paths AS (
                    SELECT category_key, name_ar, name_en, sort_order,
                           coalesce(nullif(name_en,''), name_ar)::text AS path_en,
                           coalesce(nullif(name_ar,''), name_en)::text AS path_ar
                    FROM public.catalog_category WHERE tenant_id=:tenantId AND parent_key IS NULL
                    UNION ALL
                    SELECT child.category_key, child.name_ar, child.name_en, child.sort_order,
                           parent.path_en || ' / ' || coalesce(nullif(child.name_en,''), child.name_ar),
                           parent.path_ar || ' / ' || coalesce(nullif(child.name_ar,''), child.name_en)
                    FROM public.catalog_category child JOIN paths parent ON parent.category_key=child.parent_key
                    WHERE child.tenant_id=:tenantId
                )
                SELECT category_key AS "categoryKey", coalesce(nullif(name_en,''),name_ar) AS "categoryName",
                       path_en AS "pathEn", path_ar AS "pathAr"
                FROM paths ORDER BY sort_order, path_en
                """, params));
        result.put("classifications", classifications);
        result.put("productOptions", jdbc.queryForList(
                "SELECT product.product_id AS \"productId\", COALESCE(product.name_en, product.name_ar, product.product_name) AS \"name\", " +
                        "product.sku, product.item_type AS \"itemType\" FROM " + productTable + " product " +
                        "JOIN " + branchProductTable + " branch_product ON branch_product.product_id=product.product_id " +
                        "WHERE branch_product.branch_id=:branchId AND product.lifecycle_status = 'ACTIVE' " +
                        "ORDER BY COALESCE(product.name_en, product.name_ar, product.product_name) LIMIT 500", params));
        return result;
    }

    public Optional<Map<String, Object>> findById(int companyId, int branchId, long productId) {
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);
        String branchProductTable = TenantSqlIdentifiers.inventoryBranchProductTable(companyId);
        String brandTable = TenantSqlIdentifiers.inventoryBrandTable(companyId);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("branchId", branchId)
                .addValue("productId", productId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT product.product_id AS \"productId\", product.catalog_version AS \"version\", " +
                        "product.item_type AS \"itemType\", product.lifecycle_status AS \"lifecycleStatus\", " +
                        "product.product_name AS \"productName\", product.name_ar AS \"nameAr\", product.name_en AS \"nameEn\", " +
                        "product.description_ar AS \"descriptionAr\", product.description_en AS \"descriptionEn\", " +
                        "product.sku, product.barcode, product.tracking_type AS \"trackingType\", " +
                        "product.business_line_key AS \"businessLineKey\", product.template_key AS \"templateKey\", " +
                        "branch_product.group_key AS \"groupKey\", branch_product.category_key AS \"categoryKey\", " +
                        "branch_product.subcategory_key AS \"subcategoryKey\", branch_product.group_name AS \"groupName\", " +
                        "branch_product.category_name AS \"categoryName\", branch_product.subcategory_name AS \"subcategoryName\", " +
                        "product.brand_id AS \"brandId\", brand.name_ar AS \"brandNameAr\", brand.name_en AS \"brandNameEn\", " +
                        "COALESCE(branch_product.brand, brand.name_en, brand.name_ar) AS \"brandName\", " +
                        "branch_product.model AS model, branch_product.manufacturer AS manufacturer, " +
                        "product.variant_parent_product_id AS \"variantParentProductId\", " +
                        "product.variant_attributes AS \"variantAttributes\", product.custom_fields AS \"customFields\", " +
                        "product.composition_type AS \"compositionType\", product.track_inventory AS \"trackInventory\", " +
                        "product.is_sellable AS \"sellable\", product.is_purchasable AS \"purchasable\", " +
                        "product.base_uom_code AS \"baseUomCode\", product.pricing_policy_code AS \"pricingPolicyCode\", " +
                        "product.retail_price AS \"sellPrice\", " +
                        "product.lowest_price AS \"lowestPrice\", product.buying_price AS \"buyPrice\", " +
                        "product.img_file AS \"imageUrl\", branch_product.is_active AS \"assortmentActive\", " +
                        "branch_product.reorder_level AS \"reorderLevel\", branch_product.default_supplier_id AS \"defaultSupplierId\" " +
                        "FROM " + productTable + " product " +
                        "JOIN " + branchProductTable + " branch_product ON branch_product.product_id=product.product_id " +
                        "LEFT JOIN " + brandTable + " brand ON brand.brand_id=product.brand_id " +
                        "WHERE product.product_id=:productId AND branch_product.branch_id=:branchId",
                params);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> result = normalize(rows.getFirst());
        result.put("units", listUnits(companyId, productId));
        result.put("barcodes", listBarcodes(companyId, productId));
        result.put("tags", listTags(companyId, productId));
        result.put("attachments", listAttachments(companyId, productId));
        result.put("relations", listRelations(companyId, productId));
        result.put("components", listComponents(companyId, productId));
        result.put("attributes", readAttributes(companyId, productId));
        return Optional.of(result);
    }

    public Long create(int companyId,
                       InventoryCatalogProductSaveRequest request,
                       long brandId,
                       String actor) {
        com.example.valueinsoftbackend.Service.inventory.CatalogActivityRules.requireNewProductAllowed(
                jdbc, companyId, request.getBranchId(), request.getBusinessLineKey());
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);
        MapSqlParameterSource params = coreParams(request, brandId)
                .addValue("companyName", "Company " + companyId)
                .addValue("ownerName", actor);
        return jdbc.queryForObject(
                "INSERT INTO " + productTable + " (" +
                        "product_name, retail_price, lowest_price, buying_price, company_name, product_type, " +
                        "owner_name, description, product_state, supplier_id, major, img_file, business_line_key, " +
                        "template_key, base_uom_code, tracking_type, sku, barcode, item_type, name_ar, name_en, " +
                        "description_ar, description_en, lifecycle_status, brand_id, variant_parent_product_id, " +
                        "variant_attributes, custom_fields, composition_type, track_inventory, is_sellable, is_purchasable, " +
                        "lifecycle_changed_at, lifecycle_changed_by, catalog_version, created_at, updated_at" +
                        ") VALUES (" +
                        ":productName, :sellPrice, :lowestPrice, :buyPrice, :companyName, :legacyProductType, " +
                        ":ownerName, :legacyDescription, 'New', COALESCE(:defaultSupplierId,0), :major, :imageUrl, " +
                        ":businessLineKey, :templateKey, :baseUomCode, :trackingType, :sku, :primaryBarcode, " +
                        ":itemType, :nameAr, :nameEn, :descriptionAr, :descriptionEn, :lifecycleStatus, :brandId, " +
                        ":variantParentProductId, CAST(:variantAttributes AS jsonb), CAST(:customFields AS jsonb), " +
                        ":compositionType, :trackInventory, :sellable, :purchasable, NOW(), :ownerName, 1, NOW(), NOW()" +
                        ") RETURNING product_id",
                params,
                Long.class);
    }

    public Long update(int companyId,
                       long productId,
                       InventoryCatalogProductSaveRequest request,
                       long brandId,
                       String actor) {
        com.example.valueinsoftbackend.Service.inventory.CatalogActivityRules.requireNewProductAllowed(
                jdbc, companyId, request.getBranchId(), request.getBusinessLineKey());
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);
        MapSqlParameterSource params = coreParams(request, brandId)
                .addValue("productId", productId)
                .addValue("actor", actor);
        List<Long> versions = jdbc.query(
                "UPDATE " + productTable + " SET " +
                        "product_name=:productName, retail_price=:sellPrice, lowest_price=:lowestPrice, buying_price=:buyPrice, " +
                        "product_type=:legacyProductType, description=:legacyDescription, major=:major, img_file=:imageUrl, " +
                        "business_line_key=:businessLineKey, template_key=:templateKey, base_uom_code=:baseUomCode, " +
                        "tracking_type=:trackingType, sku=:sku, barcode=:primaryBarcode, item_type=:itemType, " +
                        "name_ar=:nameAr, name_en=:nameEn, description_ar=:descriptionAr, description_en=:descriptionEn, " +
                        "lifecycle_status=:lifecycleStatus, brand_id=:brandId, variant_parent_product_id=:variantParentProductId, " +
                        "variant_attributes=CAST(:variantAttributes AS jsonb), custom_fields=CAST(:customFields AS jsonb), " +
                        "composition_type=:compositionType, track_inventory=:trackInventory, is_sellable=:sellable, " +
                        "is_purchasable=:purchasable, lifecycle_changed_at=CASE WHEN lifecycle_status<>:lifecycleStatus THEN NOW() ELSE lifecycle_changed_at END, " +
                        "lifecycle_changed_by=CASE WHEN lifecycle_status<>:lifecycleStatus THEN :actor ELSE lifecycle_changed_by END, " +
                        "catalog_version=catalog_version+1, updated_at=NOW() " +
                        "WHERE product_id=:productId AND catalog_version=:expectedVersion RETURNING catalog_version",
                params,
                (rs, rowNum) -> rs.getLong(1));
        return versions.isEmpty() ? null : versions.getFirst();
    }

    public void saveAggregate(int companyId,
                              int branchId,
                              long productId,
                              InventoryCatalogProductSaveRequest request,
                              String actor) {
        String requestedCategory = request.getCategoryKey();
        if (requestedCategory != null && requestedCategory.matches("sc-new-(ar|en)-[0-9a-f-]{36}")) {
            var params = new MapSqlParameterSource("tenant", companyId);
            jdbc.queryForObject("SELECT tenant_id FROM public.tenants WHERE tenant_id=:tenant FOR NO KEY UPDATE", params, Integer.class);
            String name = request.getCategoryName() == null ? "" : request.getCategoryName().trim();
            if (name.isEmpty() || name.length() > 100) {
                throw new com.example.valueinsoftbackend.ExceptionPack.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                        "SHARED_CATEGORY_NAME_INVALID", "Enter a category name");
            }
            var matching = jdbc.queryForList("""
                    SELECT category_key FROM public.catalog_category WHERE tenant_id=:tenant AND parent_key IS NULL
                    AND lower(coalesce(nullif(name_en,''),name_ar))=lower(:name)
                    """, params.addValue("name", name), String.class);
            if (matching.isEmpty()) {
                String key = "sc-" + requestedCategory.substring(10);
                jdbc.update("""
                        INSERT INTO public.catalog_category(tenant_id,category_key,name_en,name_ar,sort_order)
                        VALUES (:tenant,:key,:en,:ar,COALESCE((SELECT MAX(sort_order)+1 FROM public.catalog_category
                                                               WHERE tenant_id=:tenant AND parent_key IS NULL),1))
                        """, params.addValue("key", key).addValue("en", requestedCategory.startsWith("sc-new-en-") ? name : null)
                            .addValue("ar", requestedCategory.startsWith("sc-new-ar-") ? name : null));
                request.setCategoryKey(key);
            } else {
                request.setCategoryKey(matching.getFirst());
            }
        }
        if (request.getCategoryKey() != null && request.getCategoryKey().startsWith("sc-")) {
            List<String> names = jdbc.queryForList("""
                    SELECT coalesce(nullif(name_en,''),name_ar) FROM public.catalog_category
                    WHERE tenant_id=:tenant AND category_key=:key FOR SHARE
                    """, new MapSqlParameterSource("tenant",companyId).addValue("key",request.getCategoryKey()), String.class);
            if (names.isEmpty()) {
                throw new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "SHARED_CATEGORY_INVALID", "Shared category does not exist");
            }
            request.setCategoryName(names.getFirst());
            request.setGroupKey(null);
            request.setGroupName(null);
            request.setSubcategoryKey(null);
            request.setSubcategoryName(null);
        }
        saveAssortment(companyId, branchId, productId, request, actor);
        replaceUnits(companyId, productId, request.getUnits());
        replaceBarcodes(companyId, productId, request.getBarcodes());
        replaceTags(companyId, productId, request.getTags());
        replaceAttachments(companyId, productId, request.getAttachments(), actor);
        replaceRelations(companyId, productId, request.getRelations());
        replaceComponents(companyId, productId, request.getComponents());
        replaceAttributes(companyId, productId, request.getAttributes());
    }

    public long resolveBrand(int companyId, Long brandId, String brandName) {
        String table = TenantSqlIdentifiers.inventoryBrandTable(companyId);
        if (brandId != null) {
            Long found = jdbc.query(
                    "SELECT brand_id FROM " + table + " WHERE brand_id=:brandId",
                    new MapSqlParameterSource("brandId", brandId),
                    rs -> rs.next() ? rs.getLong(1) : null);
            if (found != null) {
                return found;
            }
        }
        String normalizedName = hasText(brandName) ? brandName.trim() : "Unbranded";
        String key = "brand_" + Integer.toUnsignedString(normalizedName.toLowerCase().hashCode(), 36);
        return jdbc.queryForObject(
                "INSERT INTO " + table + " (brand_key, name_en) VALUES (:key,:name) " +
                        "ON CONFLICT (brand_key) DO UPDATE SET name_en=EXCLUDED.name_en, updated_at=NOW() RETURNING brand_id",
                new MapSqlParameterSource().addValue("key", key).addValue("name", normalizedName),
                Long.class);
    }

    public BigDecimal unresolvedStock(int companyId, long productId) {
        String table = TenantSqlIdentifiers.inventoryBranchStockBalanceTable(companyId);
        BigDecimal value = jdbc.queryForObject(
                "SELECT COALESCE(SUM(quantity),0)+COALESCE(SUM(reserved_qty),0) FROM " + table + " WHERE product_id=:productId",
                new MapSqlParameterSource("productId", productId),
                BigDecimal.class);
        return value == null ? BigDecimal.ZERO : value;
    }

    public Map<String, String> uomDimensions(int companyId) {
        String table = TenantSqlIdentifiers.inventoryUomUnitTable(companyId);
        Map<String, String> result = new LinkedHashMap<>();
        jdbc.queryForList("SELECT uom_code, dimension_key FROM " + table, new MapSqlParameterSource())
                .forEach(row -> result.put(String.valueOf(row.get("uom_code")), String.valueOf(row.get("dimension_key"))));
        return result;
    }

    public List<String> requiredAttributeKeys(int companyId, String templateKey) {
        String definitions = TenantSqlIdentifiers.inventoryAttributeDefinitionTable(companyId);
        String templates = TenantSqlIdentifiers.inventoryProductTemplateTable(companyId);
        String bindings = TenantSqlIdentifiers.inventoryTemplateAttributeTable(companyId);
        return jdbc.queryForList(
                "SELECT definition.attribute_key FROM " + bindings + " binding " +
                        "JOIN " + templates + " template ON template.template_id=binding.template_id " +
                        "JOIN " + definitions + " definition ON definition.attribute_id=binding.attribute_id " +
                        "WHERE template.template_key=:templateKey AND template.is_active " +
                        "AND (binding.is_required OR definition.is_required)",
                new MapSqlParameterSource("templateKey", templateKey),
                String.class);
    }

    public Long updateLifecycle(int companyId,
                                long productId,
                                long expectedVersion,
                                String status,
                                String reason,
                                boolean allowStockArchive,
                                String actor) {
        com.example.valueinsoftbackend.Service.inventory.CatalogActivityRules.requireNewProductAllowed(
                jdbc, companyId, request.getBranchId(), request.getBusinessLineKey());
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);
        if (allowStockArchive) {
            jdbc.getJdbcTemplate().execute("SELECT set_config('app.inventory_allow_stock_archive','on',true)");
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("productId", productId)
                .addValue("expectedVersion", expectedVersion)
                .addValue("status", status)
                .addValue("reason", reason)
                .addValue("actor", actor);
        List<Long> versions = jdbc.query(
                "UPDATE " + productTable + " SET lifecycle_status=:status, lifecycle_reason=:reason, " +
                        "lifecycle_changed_at=NOW(), lifecycle_changed_by=:actor, catalog_version=catalog_version+1, updated_at=NOW() " +
                        "WHERE product_id=:productId AND catalog_version=:expectedVersion RETURNING catalog_version",
                params,
                (rs, rowNum) -> rs.getLong(1));
        return versions.isEmpty() ? null : versions.getFirst();
    }

    public void audit(int companyId,
                      long productId,
                      String action,
                      String actor,
                      String reason,
                      Object before,
                      Object after) {
        String table = TenantSqlIdentifiers.inventoryCatalogAuditTable(companyId);
        jdbc.update(
                "INSERT INTO " + table + " (product_id,action,actor_name,reason,before_snapshot,after_snapshot) " +
                        "VALUES (:productId,:action,:actor,:reason,CAST(:before AS jsonb),CAST(:after AS jsonb))",
                new MapSqlParameterSource()
                        .addValue("productId", productId)
                        .addValue("action", action)
                        .addValue("actor", actor)
                        .addValue("reason", reason)
                        .addValue("before", json(before))
                        .addValue("after", json(after)));
    }

    private void saveAssortment(int companyId,
                                int branchId,
                                long productId,
                                InventoryCatalogProductSaveRequest request,
                                String actor) {
        String table = TenantSqlIdentifiers.inventoryBranchProductTable(companyId);
        InventoryCatalogProductSaveRequest.AssortmentInput assortment = request.getAssortment();
        jdbc.update(
                "INSERT INTO " + table + " (branch_id,product_id,is_active,reorder_level,default_supplier_id,assigned_by," +
                        "group_key,category_key,subcategory_key,group_name,category_name,subcategory_name,assigned_at,created_at,updated_at) " +
                        "VALUES (:branchId,:productId,:active,:reorder,:supplier,:actor,:groupKey,:categoryKey,:subcategoryKey," +
                        ":groupName,:categoryName,:subcategoryName,NOW(),NOW(),NOW()) " +
                        "ON CONFLICT (branch_id,product_id) DO UPDATE SET is_active=EXCLUDED.is_active,reorder_level=EXCLUDED.reorder_level," +
                        "default_supplier_id=EXCLUDED.default_supplier_id,group_key=EXCLUDED.group_key,category_key=EXCLUDED.category_key," +
                        "subcategory_key=EXCLUDED.subcategory_key,group_name=EXCLUDED.group_name,category_name=EXCLUDED.category_name," +
                        "subcategory_name=EXCLUDED.subcategory_name,updated_at=NOW()",
                new MapSqlParameterSource()
                        .addValue("branchId", branchId).addValue("productId", productId)
                        .addValue("active", assortment.getActive()).addValue("reorder", assortment.getReorderLevel())
                        .addValue("supplier", assortment.getDefaultSupplierId()).addValue("actor", actor)
                        .addValue("groupKey", request.getGroupKey()).addValue("categoryKey", request.getCategoryKey())
                        .addValue("subcategoryKey", request.getSubcategoryKey()).addValue("groupName", request.getGroupName())
                        .addValue("categoryName", request.getCategoryName()).addValue("subcategoryName", request.getSubcategoryName()));
    }

    private void replaceUnits(int companyId, long productId, List<InventoryCatalogProductSaveRequest.UnitInput> units) {
        String table = TenantSqlIdentifiers.inventoryProductUomOptionTable(companyId);
        MapSqlParameterSource product = new MapSqlParameterSource("productId", productId);
        jdbc.update("DELETE FROM " + table + " WHERE product_id=:productId", product);
        for (InventoryCatalogProductSaveRequest.UnitInput unit : safe(units)) {
            jdbc.update(
                    "INSERT INTO " + table + " (product_id,uom_code,usage_type,factor_to_base,sale_price,purchase_price," +
                            "is_default_sale,is_default_purchase,is_active) VALUES " +
                            "(:productId,:uom,:usage,:factor,:sale,:purchase,:defaultSale,:defaultPurchase,:active)",
                    new MapSqlParameterSource().addValue("productId", productId).addValue("uom", unit.getUomCode())
                            .addValue("usage", unit.getUsageType()).addValue("factor", unit.getFactorToBase())
                            .addValue("sale", unit.getSalePrice()).addValue("purchase", unit.getPurchasePrice())
                            .addValue("defaultSale", unit.getDefaultSale()).addValue("defaultPurchase", unit.getDefaultPurchase())
                            .addValue("active", unit.getActive()));
        }
    }

    private void replaceBarcodes(int companyId, long productId, List<InventoryCatalogProductSaveRequest.BarcodeInput> values) {
        String table = TenantSqlIdentifiers.inventoryProductBarcodeTable(companyId);
        jdbc.update("DELETE FROM " + table + " WHERE product_id=:productId", new MapSqlParameterSource("productId", productId));
        for (InventoryCatalogProductSaveRequest.BarcodeInput value : safe(values)) {
            jdbc.update(
                    "INSERT INTO " + table + " (product_id,uom_code,barcode,barcode_type,is_primary,is_active) " +
                            "VALUES (:productId,:uom,:barcode,:type,:primary,:active)",
                    new MapSqlParameterSource().addValue("productId", productId).addValue("uom", value.getUomCode())
                            .addValue("barcode", value.getBarcode()).addValue("type", value.getBarcodeType())
                            .addValue("primary", value.getPrimary()).addValue("active", value.getActive()));
        }
    }

    private void replaceTags(int companyId, long productId, List<InventoryCatalogProductSaveRequest.TagInput> values) {
        String tagTable = TenantSqlIdentifiers.inventoryTagTable(companyId);
        String linkTable = TenantSqlIdentifiers.inventoryProductTagTable(companyId);
        jdbc.update("DELETE FROM " + linkTable + " WHERE product_id=:productId", new MapSqlParameterSource("productId", productId));
        for (InventoryCatalogProductSaveRequest.TagInput value : safe(values)) {
            Long tagId = jdbc.queryForObject(
                    "INSERT INTO " + tagTable + " (tag_key,name_ar,name_en,color) VALUES (:key,:nameAr,:nameEn,:color) " +
                            "ON CONFLICT (tag_key) DO UPDATE SET name_ar=COALESCE(EXCLUDED.name_ar,inventory_tag.name_ar)," +
                            "name_en=COALESCE(EXCLUDED.name_en,inventory_tag.name_en),color=COALESCE(EXCLUDED.color,inventory_tag.color)," +
                            "updated_at=NOW() RETURNING tag_id",
                    new MapSqlParameterSource().addValue("key", value.getKey()).addValue("nameAr", value.getNameAr())
                            .addValue("nameEn", value.getNameEn()).addValue("color", value.getColor()),
                    Long.class);
            jdbc.update("INSERT INTO " + linkTable + " (product_id,tag_id) VALUES (:productId,:tagId)",
                    new MapSqlParameterSource().addValue("productId", productId).addValue("tagId", tagId));
        }
    }

    private void replaceAttachments(int companyId,
                                    long productId,
                                    List<InventoryCatalogProductSaveRequest.AttachmentInput> values,
                                    String actor) {
        String table = TenantSqlIdentifiers.inventoryProductAttachmentTable(companyId);
        jdbc.update("DELETE FROM " + table + " WHERE product_id=:productId", new MapSqlParameterSource("productId", productId));
        for (InventoryCatalogProductSaveRequest.AttachmentInput value : safe(values)) {
            jdbc.update(
                    "INSERT INTO " + table + " (product_id,attachment_type,file_name,file_url,mime_type,expires_on,is_primary,sort_order,created_by) " +
                            "VALUES (:productId,:type,:fileName,:fileUrl,:mimeType,:expiresOn,:primary,:sortOrder,:actor)",
                    new MapSqlParameterSource().addValue("productId", productId).addValue("type", value.getType())
                            .addValue("fileName", value.getFileName()).addValue("fileUrl", value.getFileUrl())
                            .addValue("mimeType", value.getMimeType()).addValue("expiresOn", value.getExpiresOn())
                            .addValue("primary", value.getPrimary()).addValue("sortOrder", value.getSortOrder())
                            .addValue("actor", actor));
        }
    }

    private void replaceRelations(int companyId, long productId, List<InventoryCatalogProductSaveRequest.RelationInput> values) {
        String table = TenantSqlIdentifiers.inventoryProductRelationTable(companyId);
        jdbc.update("DELETE FROM " + table + " WHERE product_id=:productId", new MapSqlParameterSource("productId", productId));
        for (InventoryCatalogProductSaveRequest.RelationInput value : safe(values)) {
            jdbc.update(
                    "INSERT INTO " + table + " (product_id,related_product_id,relation_type,priority,note) " +
                            "VALUES (:productId,:relatedId,:type,:priority,:note)",
                    new MapSqlParameterSource().addValue("productId", productId).addValue("relatedId", value.getRelatedProductId())
                            .addValue("type", value.getType()).addValue("priority", value.getPriority()).addValue("note", value.getNote()));
        }
    }

    private void replaceComponents(int companyId, long productId, List<InventoryCatalogProductSaveRequest.ComponentInput> values) {
        String table = TenantSqlIdentifiers.inventoryProductComponentTable(companyId);
        jdbc.update("DELETE FROM " + table + " WHERE parent_product_id=:productId", new MapSqlParameterSource("productId", productId));
        for (InventoryCatalogProductSaveRequest.ComponentInput value : safe(values)) {
            jdbc.update(
                    "INSERT INTO " + table + " (parent_product_id,component_product_id,quantity,uom_code,is_optional,sort_order) " +
                            "VALUES (:productId,:componentId,:quantity,:uom,:optional,:sortOrder)",
                    new MapSqlParameterSource().addValue("productId", productId).addValue("componentId", value.getComponentProductId())
                            .addValue("quantity", value.getQuantity()).addValue("uom", value.getUomCode())
                            .addValue("optional", value.getOptional()).addValue("sortOrder", value.getSortOrder()));
        }
    }

    private void replaceAttributes(int companyId, long productId, Map<String, Object> values) {
        String valueTable = TenantSqlIdentifiers.inventoryProductAttributeValueTable(companyId);
        String definitionTable = TenantSqlIdentifiers.inventoryAttributeDefinitionTable(companyId);
        jdbc.update("DELETE FROM " + valueTable + " WHERE product_id=:productId", new MapSqlParameterSource("productId", productId));
        if (values == null) {
            return;
        }
        values.forEach((key, value) -> jdbc.update(
                "INSERT INTO " + valueTable + " (product_id,attribute_id,value_jsonb,updated_at) " +
                        "SELECT :productId,attribute_id,CAST(:value AS jsonb),NOW() FROM " + definitionTable +
                        " WHERE attribute_key=:key ON CONFLICT (product_id,attribute_id) DO UPDATE " +
                        "SET value_jsonb=EXCLUDED.value_jsonb,updated_at=NOW()",
                new MapSqlParameterSource().addValue("productId", productId).addValue("key", key).addValue("value", json(value))));
    }

    private List<Map<String, Object>> listUnits(int companyId, long productId) {
        return queryList(companyId, productId, TenantSqlIdentifiers.inventoryProductUomOptionTable(companyId),
                "product_id", "SELECT product_uom_id AS \"productUomId\",uom_code AS \"uomCode\",usage_type AS \"usageType\"," +
                        "factor_to_base AS \"factorToBase\",sale_price AS \"salePrice\",purchase_price AS \"purchasePrice\"," +
                        "is_default_sale AS \"defaultSale\",is_default_purchase AS \"defaultPurchase\",is_active AS active FROM ");
    }

    private List<Map<String, Object>> listBarcodes(int companyId, long productId) {
        return queryList(companyId, productId, TenantSqlIdentifiers.inventoryProductBarcodeTable(companyId),
                "product_id", "SELECT product_barcode_id AS \"productBarcodeId\",uom_code AS \"uomCode\",barcode," +
                        "barcode_type AS \"barcodeType\",is_primary AS \"primary\",is_active AS active FROM ");
    }

    private List<Map<String, Object>> listTags(int companyId, long productId) {
        String tags = TenantSqlIdentifiers.inventoryTagTable(companyId);
        String links = TenantSqlIdentifiers.inventoryProductTagTable(companyId);
        return normalizeList(jdbc.queryForList(
                "SELECT tag.tag_id AS \"tagId\",tag.tag_key AS key,tag.name_ar AS \"nameAr\",tag.name_en AS \"nameEn\",tag.color " +
                        "FROM " + tags + " tag JOIN " + links + " link ON link.tag_id=tag.tag_id WHERE link.product_id=:productId ORDER BY tag.tag_key",
                new MapSqlParameterSource("productId", productId)));
    }

    private List<Map<String, Object>> listAttachments(int companyId, long productId) {
        return queryList(companyId, productId, TenantSqlIdentifiers.inventoryProductAttachmentTable(companyId),
                "product_id", "SELECT attachment_id AS \"attachmentId\",attachment_type AS type,file_name AS \"fileName\"," +
                        "file_url AS \"fileUrl\",mime_type AS \"mimeType\",expires_on AS \"expiresOn\",is_primary AS \"primary\",sort_order AS \"sortOrder\" FROM ");
    }

    private List<Map<String, Object>> listRelations(int companyId, long productId) {
        return queryList(companyId, productId, TenantSqlIdentifiers.inventoryProductRelationTable(companyId),
                "product_id", "SELECT related_product_id AS \"relatedProductId\",relation_type AS type,priority,note FROM ");
    }

    private List<Map<String, Object>> listComponents(int companyId, long productId) {
        return queryList(companyId, productId, TenantSqlIdentifiers.inventoryProductComponentTable(companyId),
                "parent_product_id", "SELECT component_product_id AS \"componentProductId\",quantity,uom_code AS \"uomCode\"," +
                        "is_optional AS optional,sort_order AS \"sortOrder\" FROM ");
    }

    private Map<String, Object> readAttributes(int companyId, long productId) {
        String values = TenantSqlIdentifiers.inventoryProductAttributeValueTable(companyId);
        String definitions = TenantSqlIdentifiers.inventoryAttributeDefinitionTable(companyId);
        Map<String, Object> result = new LinkedHashMap<>();
        jdbc.query(
                "SELECT definition.attribute_key,value.value_jsonb FROM " + values + " value JOIN " + definitions +
                        " definition ON definition.attribute_id=value.attribute_id WHERE value.product_id=:productId",
                new MapSqlParameterSource("productId", productId),
                rs -> {
                    result.put(rs.getString(1), parseJson(rs.getObject(2)));
                });
        return result;
    }

    private List<Map<String, Object>> queryList(int companyId,
                                                long productId,
                                                String table,
                                                String idColumn,
                                                String selectPrefix) {
        return normalizeList(jdbc.queryForList(
                selectPrefix + table + " WHERE " + idColumn + "=:productId ORDER BY 1",
                new MapSqlParameterSource("productId", productId)));
    }

    private MapSqlParameterSource coreParams(InventoryCatalogProductSaveRequest request, long brandId) {
        String productName = hasText(request.getNameEn()) ? request.getNameEn().trim() : request.getNameAr().trim();
        String primaryBarcode = safe(request.getBarcodes()).stream()
                .filter(item -> Boolean.TRUE.equals(item.getPrimary()))
                .map(InventoryCatalogProductSaveRequest.BarcodeInput::getBarcode)
                .findFirst()
                .orElseGet(() -> safe(request.getBarcodes()).stream()
                        .map(InventoryCatalogProductSaveRequest.BarcodeInput::getBarcode).findFirst().orElse(null));
        return new MapSqlParameterSource()
                .addValue("productName", productName).addValue("sellPrice", request.getSellPrice())
                .addValue("lowestPrice", request.getLowestPrice()).addValue("buyPrice", request.getBuyPrice())
                .addValue("legacyProductType", request.getItemType()).addValue("legacyDescription",
                        hasText(request.getDescriptionEn()) ? request.getDescriptionEn() : request.getDescriptionAr())
                .addValue("major", hasText(request.getCategoryName()) ? request.getCategoryName() : request.getBusinessLineKey())
                .addValue("imageUrl", request.getImageUrl()).addValue("businessLineKey", request.getBusinessLineKey())
                .addValue("templateKey", request.getTemplateKey()).addValue("baseUomCode", request.getBaseUomCode())
                .addValue("trackingType", request.getTrackingType()).addValue("sku", request.getSku())
                .addValue("primaryBarcode", primaryBarcode).addValue("itemType", request.getItemType())
                .addValue("nameAr", trimToNull(request.getNameAr())).addValue("nameEn", trimToNull(request.getNameEn()))
                .addValue("descriptionAr", trimToNull(request.getDescriptionAr())).addValue("descriptionEn", trimToNull(request.getDescriptionEn()))
                .addValue("lifecycleStatus", request.getLifecycleStatus()).addValue("brandId", brandId)
                .addValue("variantParentProductId", request.getVariantParentProductId())
                .addValue("variantAttributes", json(request.getVariantAttributes())).addValue("customFields", json(request.getCustomFields()))
                .addValue("compositionType", request.getCompositionType()).addValue("trackInventory", request.getTrackInventory())
                .addValue("sellable", request.getSellable()).addValue("purchasable", request.getPurchasable())
                .addValue("defaultSupplierId", request.getAssortment().getDefaultSupplierId())
                .addValue("expectedVersion", request.getExpectedVersion());
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Unable to serialize catalog data", exception);
        }
    }

    private Object parseJson(Object value) {
        if (value == null) {
            return null;
        }
        String jsonValue = value instanceof PGobject pgobject ? pgobject.getValue() : value.toString();
        try {
            return objectMapper.readValue(jsonValue, Object.class);
        } catch (JsonProcessingException exception) {
            return jsonValue;
        }
    }

    private Map<String, Object> normalize(Map<String, Object> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(key, value instanceof PGobject ? parseJson(value) : value));
        return result;
    }

    private List<Map<String, Object>> normalizeList(List<Map<String, Object>> source) {
        List<Map<String, Object>> result = new ArrayList<>();
        source.forEach(row -> result.add(normalize(row)));
        return result;
    }

    private static <T> List<T> safe(List<T> value) {
        return value == null ? List.of() : value;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String trimToNull(String value) {
        return hasText(value) ? value.trim() : null;
    }
}
