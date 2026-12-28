package com.example.valueinsoftbackend.DatabaseRequests.InventoryWorkspace;

import com.example.valueinsoftbackend.Model.InventoryWorkspace.*;
import com.example.valueinsoftbackend.Model.Request.InventoryWorkspace.InventoryCatalogBrowseRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryWorkspace.InventoryQuickFindRequest;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

@Repository
@Slf4j
public class DbInventoryProductQueryGateway implements InventoryProductQueryGateway {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public DbInventoryProductQueryGateway(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static final RowMapper<InventoryCatalogItem> CATALOG_ROW_MAPPER = (rs, rowNum) -> {
        InventoryCatalogItem item = new InventoryCatalogItem();
        item.setProductId(rs.getLong("productId"));
        item.setProductName(rs.getString("productName"));
        item.setNameAr(rs.getString("nameAr"));
        item.setNameEn(rs.getString("nameEn"));
        item.setItemType(rs.getString("itemType"));
        item.setBaseUomCode(rs.getString("baseUomCode"));
        item.setLifecycleStatus(rs.getString("lifecycleStatus"));
        item.setSku(rs.getString("sku"));
        item.setBarcode(rs.getString("barcode"));
        item.setSerial(rs.getString("serial"));
        item.setImgFile(rs.getString("imgFile"));
        item.setTrackingType(rs.getString("trackingType"));
        item.setProductUnitIds(toLongList(rs.getArray("productUnitIds")));
        item.setUnitIdentifiers(toStringList(rs.getArray("unitIdentifiers")));
        item.setUnitCosts(toBigDecimalList(rs.getArray("unitCosts")));
        item.setUnitSupplierIds(toLongList(rs.getArray("unitSupplierIds")));
        item.setUnitSupplierNames(toStringList(rs.getArray("unitSupplierNames")));
        item.setBusinessLineKey(rs.getString("businessLineKey"));
        item.setTemplateKey(rs.getString("templateKey"));
        item.setGroupKey(rs.getString("groupKey"));
        item.setCategoryKey(rs.getString("categoryKey"));
        item.setSubcategoryKey(rs.getString("subcategoryKey"));
        item.setGroupName(rs.getString("groupName"));
        item.setCategoryName(rs.getString("categoryName"));
        item.setSubcategoryName(rs.getString("subcategoryName"));
        item.setBrand(rs.getString("brand"));
        item.setModel(rs.getString("model"));
        item.setManufacturer(rs.getString("manufacturer"));
        item.setTaxonomyVersion(rs.getInt("taxonomyVersion"));
        item.setSupplierId(rs.getInt("supplierId"));
        item.setSupplierName(rs.getString("supplierName"));
        item.setQuantityOnHand(rs.getInt("quantity"));
        item.setReservedQuantity(rs.getInt("reservedQuantity"));
        item.setAvailableQuantity(rs.getInt("availableQuantity"));
        item.setIncomingQuantity(rs.getInt("incomingQuantity"));
        item.setForecastQuantity(rs.getInt("forecastQuantity"));
        item.setReorderPoint(rs.getInt("reorderPoint"));
        item.setBalanceVersion(rs.getLong("balanceVersion"));
        
        item.setStockStatus(rs.getString("stockStatus"));
        item.setLowStock(rs.getBoolean("lowStock"));
        item.setSellable(true);
        item.setUsed("Used".equalsIgnoreCase(rs.getString("pState")));
        item.setSellPrice(rs.getInt("sellPrice"));
        item.setBuyPrice(rs.getInt("buyPrice"));
        item.setMarginPct(rs.getBigDecimal("marginPct"));
        item.setLastMovementAt(rs.getTimestamp("lastMovementAt") == null
                ? null
                : rs.getTimestamp("lastMovementAt").toString());
        item.setUpdatedAt(rs.getTimestamp("updated_at").toString());
        return item;
    };

    private static List<Long> toLongList(Array sqlArray) throws SQLException {
        if (sqlArray == null) {
            return new ArrayList<>();
        }
        Object value = sqlArray.getArray();
        if (value instanceof Long[] ids) {
            return new ArrayList<>(Arrays.asList(ids));
        }
        if (value instanceof Number[] ids) {
            List<Long> result = new ArrayList<>(ids.length);
            for (Number id : ids) {
                if (id != null) {
                    result.add(id.longValue());
                }
            }
            return result;
        }
        if (value instanceof Object[] ids) {
            List<Long> result = new ArrayList<>(ids.length);
            for (Object id : ids) {
                if (id instanceof Number number) {
                    result.add(number.longValue());
                }
            }
            return result;
        }
        return new ArrayList<>();
    }

    private static List<String> toStringList(Array sqlArray) throws SQLException {
        if (sqlArray == null) {
            return new ArrayList<>();
        }
        Object value = sqlArray.getArray();
        if (value instanceof String[] identifiers) {
            return new ArrayList<>(Arrays.asList(identifiers));
        }
        if (value instanceof Object[] identifiers) {
            List<String> result = new ArrayList<>(identifiers.length);
            for (Object identifier : identifiers) {
                if (identifier != null && !identifier.toString().isBlank()) {
                    result.add(identifier.toString());
                }
            }
            return result;
        }
        return new ArrayList<>();
    }

    private static List<java.math.BigDecimal> toBigDecimalList(Array sqlArray) throws SQLException {
        if (sqlArray == null) {
            return new ArrayList<>();
        }
        Object value = sqlArray.getArray();
        List<java.math.BigDecimal> result = new ArrayList<>();
        if (value instanceof Object[] costs) {
            for (Object cost : costs) {
                if (cost instanceof java.math.BigDecimal decimal) {
                    result.add(decimal);
                } else if (cost instanceof Number number) {
                    result.add(java.math.BigDecimal.valueOf(number.doubleValue()));
                } else if (cost != null) {
                    result.add(new java.math.BigDecimal(cost.toString()));
                }
            }
        }
        return result;
    }

    @Override
    public InventoryQuickFindResponse quickFind(String actorName, InventoryQuickFindRequest request) {
        log.debug("Quick find inventory for company {} branch {} query={}", request.getCompanyId(), request.getBranchId(), request.getQuery());
        
        InventoryQuickFindResponse response = new InventoryQuickFindResponse();
        response.setMode("quickFind");
        response.setQuery(request.getQuery());

        String query = request.getQuery().trim();
        if (query.isEmpty()) {
            response.setEmptyReason("EMPTY_QUERY");
            return response;
        }

        // 1. Try direct ID match if numeric
        if (query.matches("^\\d+$")) {
            InventoryCatalogItem item = findById(request.getCompanyId(), request.getBranchId(), Long.parseLong(query));
            if (item != null) {
                response.setResolvedType("PRODUCT_ID");
                response.setMatchedBy("ID");
                response.setExactMatch(new InventoryExactMatchResult(true, "ID", item));
                return response;
            }
        }

        // 2. Try Serial/Barcode match
        InventoryCatalogItem barcodeItem = findBySerial(request.getCompanyId(), request.getBranchId(), query);
        if (barcodeItem != null) {
            response.setResolvedType("BARCODE");
            response.setMatchedBy("SERIAL");
            response.setExactMatch(new InventoryExactMatchResult(true, "BARCODE", barcodeItem));
            return response;
        }

        // 3. Fallback to fuzzy name search
        List<InventoryCatalogItem> fallbacks = searchByName(request.getCompanyId(), request.getBranchId(), query, 10);
        response.setFallbackMatches(new ArrayList<>(fallbacks));
        response.setResolvedType("FUZZY_NAME");
        
        if (fallbacks.isEmpty()) {
            response.setEmptyReason("NO_MATCHES");
        }

        return response;
    }

    @Override
    public InventoryCatalogBrowseResponse browseCatalog(String actorName, InventoryCatalogBrowseRequest request) {
        int companyId = request.getCompanyId();
        int branchId = request.getBranchId();
        
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);
        String branchProductTable = TenantSqlIdentifiers.inventoryBranchProductTable(companyId);
        String stockTable = TenantSqlIdentifiers.inventoryBranchStockBalanceTable(companyId);
        String ledgerTable = TenantSqlIdentifiers.inventoryStockLedgerTable(companyId);
        String unitTable = TenantSqlIdentifiers.inventoryProductUnitTable(companyId);
        String supplierTable = TenantSqlIdentifiers.supplierTable(companyId, branchId);
        String effectiveQuantitySql = effectiveQuantitySql("p", "st", "serialized_stock");
        InventoryCatalogFilters filters = request.getFilters();
        int lowStockThreshold = resolveLowStockThreshold(filters);
        boolean excludeSerializedFromLowStock = filters != null && Boolean.TRUE.equals(filters.getExcludeSerializedFromLowStock());
        boolean includeOutOfStockInLowStock = filters == null || !Boolean.FALSE.equals(filters.getIncludeOutOfStockInLowStock());
        String lowStockConditionSql = buildLowStockCondition(
                effectiveQuantitySql,
                "p",
                includeOutOfStockInLowStock,
                excludeSerializedFromLowStock
        );

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ")
           .append("p.product_id AS \"productId\", ")
           .append("p.product_name AS \"productName\", ")
           .append("p.name_ar AS \"nameAr\", ")
           .append("p.name_en AS \"nameEn\", ")
           .append("COALESCE(p.item_type, 'PRODUCT') AS \"itemType\", p.base_uom_code AS \"baseUomCode\", ")
           .append("COALESCE(p.lifecycle_status, 'ACTIVE') AS \"lifecycleStatus\", ")
           .append("p.sku AS sku, ")
           .append("p.serial AS serial, ")
           .append("p.barcode AS barcode, ")
           .append("p.img_file AS \"imgFile\", ")
           .append("COALESCE(p.tracking_type, 'QUANTITY') AS \"trackingType\", ")
           .append("COALESCE(serialized_stock.product_unit_ids, ARRAY[]::bigint[]) AS \"productUnitIds\", ")
           .append("COALESCE(serialized_stock.unit_identifiers, ARRAY[]::text[]) AS \"unitIdentifiers\", ")
           .append("COALESCE(serialized_stock.unit_costs, ARRAY[]::numeric[]) AS \"unitCosts\", ")
           .append("COALESCE(serialized_stock.unit_supplier_ids, ARRAY[]::bigint[]) AS \"unitSupplierIds\", ")
           .append("COALESCE(serialized_stock.unit_supplier_names, ARRAY[]::text[]) AS \"unitSupplierNames\", ")
           .append("p.business_line_key AS \"businessLineKey\", ")
           .append("p.template_key AS \"templateKey\", ")
           .append("ibp.group_key AS \"groupKey\", ")
           .append("ibp.category_key AS \"categoryKey\", ")
           .append("ibp.subcategory_key AS \"subcategoryKey\", ")
           .append("ibp.group_name AS \"groupName\", ")
           .append("COALESCE(ibp.category_name, p.major) AS \"categoryName\", ")
           .append("COALESCE(ibp.subcategory_name, p.product_type) AS \"subcategoryName\", ")
           .append("ibp.brand AS brand, ")
           .append("ibp.model AS model, ")
           .append("ibp.manufacturer AS manufacturer, ")
           .append("COALESCE(ibp.taxonomy_version, 0) AS \"taxonomyVersion\", ")
           .append("ibp.default_supplier_id AS \"supplierId\", ")
           .append("s.\"SupplierName\" AS \"supplierName\", ")
           .append(effectiveQuantitySql).append(" AS quantity, ")
           .append("COALESCE(st.reserved_qty, 0) AS \"reservedQuantity\", ")
           .append("GREATEST(").append(effectiveQuantitySql).append(" - COALESCE(st.reserved_qty, 0), 0) AS \"availableQuantity\", ")
           .append("0 AS \"incomingQuantity\", ")
           .append("GREATEST(").append(effectiveQuantitySql).append(" - COALESCE(st.reserved_qty, 0), 0) AS \"forecastQuantity\", ")
           .append("COALESCE(ibp.reorder_level, :lowStockThreshold)::integer AS \"reorderPoint\", ")
           .append("CASE WHEN ").append(effectiveQuantitySql).append(" <= 0 THEN 'OUT_OF_STOCK' WHEN ")
           .append(lowStockConditionSql).append(" THEN 'LOW_STOCK' ELSE 'IN_STOCK' END AS \"stockStatus\", ")
           .append("(").append(lowStockConditionSql).append(") AS \"lowStock\", ")
           .append("COALESCE(st.version, 0) AS \"balanceVersion\", ")
           .append("p.product_state AS \"pState\", ")
           .append("p.retail_price AS \"sellPrice\", ")
           .append("p.buying_price AS \"buyPrice\", ")
           .append("CASE WHEN COALESCE(p.retail_price, 0) > 0 THEN ((p.retail_price - COALESCE(p.buying_price, 0))::numeric / p.retail_price::numeric) * 100 ELSE NULL END AS \"marginPct\", ")
           .append("last_move.last_movement_at AS \"lastMovementAt\", ")
           .append("p.updated_at ")
           .append("FROM ").append(productTable).append(" p ")
           .append("INNER JOIN ").append(branchProductTable).append(" ibp ON ibp.product_id = p.product_id AND ibp.branch_id = :branchId AND ibp.is_active = TRUE ")
           .append("LEFT JOIN ").append(stockTable).append(" st ON st.product_id = p.product_id AND st.branch_id = :branchId ")
           .append(serializedStockJoin(unitTable, supplierTable))
           .append("LEFT JOIN LATERAL (SELECT MAX(l.created_at) AS last_movement_at FROM ").append(ledgerTable)
           .append(" l WHERE l.branch_id = :branchId AND l.product_id = p.product_id) last_move ON TRUE ")
           .append("LEFT JOIN ").append(supplierTable).append(" s ON s.\"supplierId\" = ibp.default_supplier_id ");

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("branchId", branchId);

        List<String> conditions = new ArrayList<>();
        
        if (request.getQuery() != null && !request.getQuery().isBlank()) {
            conditions.add("(p.product_name ILIKE :query OR p.name_ar ILIKE :query OR p.name_en ILIKE :query OR p.sku ILIKE :query OR p.serial ILIKE :query OR p.barcode ILIKE :query OR EXISTS (" +
                    "SELECT 1 FROM " + unitTable + " unit_search " +
                    "WHERE unit_search.product_id = p.product_id AND unit_search.branch_id = :branchId " +
                    "AND (unit_search.imei ILIKE :query OR unit_search.serial_number ILIKE :query)))");
            params.addValue("query", "%" + request.getQuery().trim() + "%");
        }

        params.addValue("lowStockThreshold", lowStockThreshold);

        if (filters != null) {
            if (hasText(filters.getBusinessLineKey())) {
                conditions.add("p.business_line_key = :businessLineKey");
                params.addValue("businessLineKey", filters.getBusinessLineKey().trim());
            }
            if (hasText(filters.getTemplateKey())) {
                conditions.add("p.template_key = :templateKey");
                params.addValue("templateKey", filters.getTemplateKey().trim());
            }
            if (filters.getSupplierId() != null) {
                conditions.add("ibp.default_supplier_id = :supplierId");
                params.addValue("supplierId", filters.getSupplierId());
            }
            if (hasText(filters.getGroupKey())) {
                conditions.add("ibp.group_key = :groupKey");
                params.addValue("groupKey", filters.getGroupKey().trim());
            }
            if (hasText(filters.getCategoryKey())) {
                conditions.add("ibp.category_key = :categoryKey");
                params.addValue("categoryKey", filters.getCategoryKey().trim());
            }
            if (hasText(filters.getSubcategoryKey())) {
                conditions.add("ibp.subcategory_key = :subcategoryKey");
                params.addValue("subcategoryKey", filters.getSubcategoryKey().trim());
            }
            if (filters.getMajor() != null && !filters.getMajor().isBlank()) {
                conditions.add("(LOWER(COALESCE(ibp.group_name, '')) = LOWER(:major) OR LOWER(COALESCE(ibp.category_name, p.major, '')) = LOWER(:major) OR LOWER(COALESCE(ibp.subcategory_name, p.product_type, '')) = LOWER(:major) OR ibp.group_key = :major OR ibp.category_key = :major OR ibp.subcategory_key = :major OR p.major = :major)");
                params.addValue("major", filters.getMajor().trim());
            }
            if (filters.getQuantityMin() != null) {
                conditions.add(effectiveQuantitySql + " >= :quantityMin");
                params.addValue("quantityMin", filters.getQuantityMin());
            }
            if (filters.getQuantityMax() != null) {
                conditions.add(effectiveQuantitySql + " <= :quantityMax");
                params.addValue("quantityMax", filters.getQuantityMax());
            }
            if (filters.getBuyPriceMin() != null) {
                conditions.add("COALESCE(p.buying_price, 0) >= :buyPriceMin");
                params.addValue("buyPriceMin", filters.getBuyPriceMin());
            }
            if (filters.getBuyPriceMax() != null) {
                conditions.add("COALESCE(p.buying_price, 0) <= :buyPriceMax");
                params.addValue("buyPriceMax", filters.getBuyPriceMax());
            }
            if (filters.getSellPriceMin() != null) {
                conditions.add("COALESCE(p.retail_price, 0) >= :sellPriceMin");
                params.addValue("sellPriceMin", filters.getSellPriceMin());
            }
            if (filters.getSellPriceMax() != null) {
                conditions.add("COALESCE(p.retail_price, 0) <= :sellPriceMax");
                params.addValue("sellPriceMax", filters.getSellPriceMax());
            }
            if (filters.getHasBarcode() != null) {
                conditions.add(Boolean.TRUE.equals(filters.getHasBarcode())
                        ? "(p.barcode IS NOT NULL AND btrim(p.barcode) <> '')"
                        : "(p.barcode IS NULL OR btrim(p.barcode) = '')");
            }
            if (filters.getHasSupplier() != null) {
                conditions.add(Boolean.TRUE.equals(filters.getHasSupplier())
                        ? "ibp.default_supplier_id IS NOT NULL"
                        : "ibp.default_supplier_id IS NULL");
            }
            if (filters.getItemState() != null && !filters.getItemState().isEmpty()) {
                conditions.add("p.product_state IN (:itemStates)");
                params.addValue("itemStates", filters.getItemState());
            }
            if (hasText(filters.getCreatedFrom())) {
                conditions.add("p.created_at >= CAST(:createdFrom AS date)");
                params.addValue("createdFrom", filters.getCreatedFrom().trim());
            }
            if (hasText(filters.getCreatedTo())) {
                conditions.add("p.created_at < CAST(:createdTo AS date) + INTERVAL '1 day'");
                params.addValue("createdTo", filters.getCreatedTo().trim());
            }
            if (hasText(filters.getLastMovementFrom())) {
                conditions.add("last_move.last_movement_at >= CAST(:lastMovementFrom AS date)");
                params.addValue("lastMovementFrom", filters.getLastMovementFrom().trim());
            }
            if (hasText(filters.getLastMovementTo())) {
                conditions.add("last_move.last_movement_at < CAST(:lastMovementTo AS date) + INTERVAL '1 day'");
                params.addValue("lastMovementTo", filters.getLastMovementTo().trim());
            }
            if (filters.getStockState() != null) {
                List<String> stockStateConditions = new ArrayList<>();
                for (String stockState : filters.getStockState()) {
                    if ("IN_STOCK".equals(stockState)) {
                        stockStateConditions.add(effectiveQuantitySql + " > 0");
                    } else if ("OUT_OF_STOCK".equals(stockState)) {
                        stockStateConditions.add(effectiveQuantitySql + " <= 0");
                    } else if ("LOW_STOCK".equals(stockState)) {
                        stockStateConditions.add(buildLowStockCondition(
                                effectiveQuantitySql,
                                "p",
                                includeOutOfStockInLowStock,
                                excludeSerializedFromLowStock
                        ));
                    }
                }
                if (!stockStateConditions.isEmpty()) {
                    conditions.add("(" + String.join(" OR ", stockStateConditions) + ")");
                }
            }
        }

        List<String> chips = request.getChips();
        if (chips != null && !chips.isEmpty()) {
            for (String chip : chips) {
                switch (chip) {
                    case "IN_STOCK":
                        conditions.add(effectiveQuantitySql + " > 0");
                        break;
                    case "OUT_OF_STOCK":
                        conditions.add(effectiveQuantitySql + " <= 0");
                        break;
                    case "LOW_STOCK":
                        conditions.add(buildLowStockCondition(
                                effectiveQuantitySql,
                                "p",
                                includeOutOfStockInLowStock,
                                excludeSerializedFromLowStock
                        ));
                        break;
                    case "USED":
                        conditions.add("p.product_state = 'Used'");
                        break;
                    case "SELLABLE":
                        // Active/Sellable items (not deleted or hidden)
                        conditions.add("p.product_state NOT IN ('DELETED', 'HIDDEN')");
                        break;
                    case "RECENTLY_ADDED":
                        conditions.add("p.updated_at >= (NOW() - INTERVAL '7 days')");
                        break;
                }
            }
        }

        if (!conditions.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", conditions));
        }

        // Sorting
        String sortField = "p.updated_at";
        String sortDir = "DESC";
        if (request.getSort() != null) {
            if ("productName".equals(request.getSort().getField())) sortField = "p.product_name";
            else if ("quantityOnHand".equals(request.getSort().getField())) sortField = effectiveQuantitySql;
            else if ("reservedQuantity".equals(request.getSort().getField())) sortField = "COALESCE(st.reserved_qty, 0)";
            else if ("availableQuantity".equals(request.getSort().getField())) sortField = "GREATEST(" + effectiveQuantitySql + " - COALESCE(st.reserved_qty, 0), 0)";
            else if ("incomingQuantity".equals(request.getSort().getField())) sortField = "0";
            else if ("forecastQuantity".equals(request.getSort().getField())) sortField = "GREATEST(" + effectiveQuantitySql + " - COALESCE(st.reserved_qty, 0), 0)";
            else if ("reorderPoint".equals(request.getSort().getField())) sortField = "COALESCE(ibp.reorder_level, :lowStockThreshold)";
            else if ("buyPrice".equals(request.getSort().getField())) sortField = "p.buying_price";
            else if ("sellPrice".equals(request.getSort().getField())) sortField = "p.retail_price";
            else if ("margin".equals(request.getSort().getField())) sortField = "CASE WHEN COALESCE(p.retail_price, 0) > 0 THEN ((p.retail_price - COALESCE(p.buying_price, 0))::numeric / p.retail_price::numeric) * 100 ELSE NULL END";
            else if ("categoryName".equals(request.getSort().getField())) sortField = "COALESCE(ibp.category_name, p.major)";
            else if ("stockStatus".equals(request.getSort().getField())) sortField = "CASE WHEN " + effectiveQuantitySql + " <= 0 THEN 2 WHEN " + lowStockConditionSql + " THEN 1 ELSE 0 END";
            else if ("lastMovementAt".equals(request.getSort().getField())) sortField = "last_move.last_movement_at";
            
            if ("asc".equalsIgnoreCase(request.getSort().getDirection())) sortDir = "ASC";
        }
        sql.append(" ORDER BY ").append(sortField).append(" ").append(sortDir).append(" NULLS LAST, p.product_id ASC");

        // Pagination
        int offset = (request.getPage() - 1) * request.getPageSize();
        sql.append(" LIMIT :limit OFFSET :offset");
        params.addValue("limit", request.getPageSize());
        params.addValue("offset", offset);

        List<InventoryCatalogItem> data = jdbcTemplate.query(sql.toString(), params, CATALOG_ROW_MAPPER);
        data.forEach((item) -> item.setLowStock(isLowStockItem(
                item,
                lowStockThreshold,
                includeOutOfStockInLowStock,
                excludeSerializedFromLowStock
        )));

        // Total count for pagination
        StringBuilder countSql = new StringBuilder("SELECT COUNT(*) FROM ").append(productTable).append(" p ");
        countSql.append("INNER JOIN ").append(branchProductTable).append(" ibp ON ibp.product_id = p.product_id AND ibp.branch_id = :branchId AND ibp.is_active = TRUE ");
        countSql.append("LEFT JOIN ").append(stockTable).append(" st ON st.product_id = p.product_id AND st.branch_id = :branchId ");
        countSql.append(serializedStockJoin(unitTable, supplierTable));
        countSql.append("LEFT JOIN LATERAL (SELECT MAX(l.created_at) AS last_movement_at FROM ")
                .append(ledgerTable)
                .append(" l WHERE l.branch_id = :branchId AND l.product_id = p.product_id) last_move ON TRUE ");
        if (!conditions.isEmpty()) {
            countSql.append(" WHERE ").append(String.join(" AND ", conditions));
        }
        Long totalRows = jdbcTemplate.queryForObject(countSql.toString(), params, Long.class);

        InventoryCatalogBrowseResponse response = new InventoryCatalogBrowseResponse();
        response.setMode("browse");
        response.setData(new ArrayList<>(data));
        response.setPagination(new InventoryPagination(
                request.getPage(),
                request.getPageSize(),
                totalRows,
                (int) Math.ceil((double) totalRows / request.getPageSize()),
                offset + data.size() < totalRows
        ));
        
        // Summary stats (simplified)
        InventorySummaryResponse summary = new InventorySummaryResponse();
        summary.setResultCount(totalRows);
        response.setSummary(summary);

        return response;
    }

    private InventoryCatalogItem findById(int companyId, int branchId, long productId) {
        String sql = getBaseSelect(companyId, branchId) + " WHERE p.product_id = :productId";
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("branchId", branchId)
                .addValue("productId", productId);
        List<InventoryCatalogItem> results = jdbcTemplate.query(sql, params, CATALOG_ROW_MAPPER);
        return results.isEmpty() ? null : results.get(0);
    }

    private InventoryCatalogItem findBySerial(int companyId, int branchId, String serial) {
        String unitTable = TenantSqlIdentifiers.inventoryProductUnitTable(companyId);
        String sql = getBaseSelect(companyId, branchId) + " WHERE p.sku = :serial OR p.serial = :serial OR p.barcode = :serial OR EXISTS (" +
                "SELECT 1 FROM " + unitTable + " unit_search " +
                "WHERE unit_search.product_id = p.product_id AND unit_search.branch_id = :branchId " +
                "AND (unit_search.imei = :serial OR unit_search.serial_number = :serial))";
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("branchId", branchId)
                .addValue("serial", serial);
        List<InventoryCatalogItem> results = jdbcTemplate.query(sql, params, CATALOG_ROW_MAPPER);
        return results.isEmpty() ? null : results.get(0);
    }

    private List<InventoryCatalogItem> searchByName(int companyId, int branchId, String name, int limit) {
        String unitTable = TenantSqlIdentifiers.inventoryProductUnitTable(companyId);
        String sql = getBaseSelect(companyId, branchId)
                + " WHERE p.product_name ILIKE :name OR p.name_ar ILIKE :name OR p.name_en ILIKE :name OR p.sku ILIKE :name OR p.barcode ILIKE :name OR p.serial ILIKE :name OR EXISTS ("
                + "SELECT 1 FROM " + unitTable + " unit_search "
                + "WHERE unit_search.product_id = p.product_id AND unit_search.branch_id = :branchId "
                + "AND (unit_search.imei ILIKE :name OR unit_search.serial_number ILIKE :name)) "
                + "ORDER BY p.product_name ASC LIMIT :limit";
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("branchId", branchId)
                .addValue("name", "%" + name + "%")
                .addValue("limit", limit);
        return jdbcTemplate.query(sql, params, CATALOG_ROW_MAPPER);
    }

    private String getBaseSelect(int companyId, int branchId) {
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);
        String branchProductTable = TenantSqlIdentifiers.inventoryBranchProductTable(companyId);
        String stockTable = TenantSqlIdentifiers.inventoryBranchStockBalanceTable(companyId);
        String ledgerTable = TenantSqlIdentifiers.inventoryStockLedgerTable(companyId);
        String unitTable = TenantSqlIdentifiers.inventoryProductUnitTable(companyId);
        String supplierTable = TenantSqlIdentifiers.supplierTable(companyId, branchId);
        String effectiveQuantitySql = effectiveQuantitySql("p", "st", "serialized_stock");
        
        return "SELECT p.product_id AS \"productId\", p.product_name AS \"productName\", " +
               "p.name_ar AS \"nameAr\", p.name_en AS \"nameEn\", " +
               "COALESCE(p.item_type, 'PRODUCT') AS \"itemType\", p.base_uom_code AS \"baseUomCode\", COALESCE(p.lifecycle_status, 'ACTIVE') AS \"lifecycleStatus\", " +
               "p.sku AS sku, p.serial AS serial, " +
               "p.barcode AS barcode, p.img_file AS \"imgFile\", COALESCE(p.tracking_type, 'QUANTITY') AS \"trackingType\", " +
               "COALESCE(serialized_stock.product_unit_ids, ARRAY[]::bigint[]) AS \"productUnitIds\", " +
               "COALESCE(serialized_stock.unit_identifiers, ARRAY[]::text[]) AS \"unitIdentifiers\", " +
               "COALESCE(serialized_stock.unit_costs, ARRAY[]::numeric[]) AS \"unitCosts\", " +
               "COALESCE(serialized_stock.unit_supplier_ids, ARRAY[]::bigint[]) AS \"unitSupplierIds\", " +
               "COALESCE(serialized_stock.unit_supplier_names, ARRAY[]::text[]) AS \"unitSupplierNames\", " +
               "p.business_line_key AS \"businessLineKey\", p.template_key AS \"templateKey\", " +
               "ibp.group_key AS \"groupKey\", ibp.category_key AS \"categoryKey\", ibp.subcategory_key AS \"subcategoryKey\", " +
               "ibp.group_name AS \"groupName\", COALESCE(ibp.category_name, p.major) AS \"categoryName\", " +
               "COALESCE(ibp.subcategory_name, p.product_type) AS \"subcategoryName\", ibp.brand AS brand, " +
               "ibp.model AS model, ibp.manufacturer AS manufacturer, COALESCE(ibp.taxonomy_version, 0) AS \"taxonomyVersion\", " +
               "ibp.default_supplier_id AS \"supplierId\", s.\"SupplierName\" AS \"supplierName\", " +
               effectiveQuantitySql + " AS quantity, COALESCE(st.reserved_qty, 0) AS \"reservedQuantity\", " +
               "GREATEST(" + effectiveQuantitySql + " - COALESCE(st.reserved_qty, 0), 0) AS \"availableQuantity\", " +
               "0 AS \"incomingQuantity\", GREATEST(" + effectiveQuantitySql + " - COALESCE(st.reserved_qty, 0), 0) AS \"forecastQuantity\", " +
               "COALESCE(ibp.reorder_level, 5)::integer AS \"reorderPoint\", " +
               "CASE WHEN " + effectiveQuantitySql + " <= 0 THEN 'OUT_OF_STOCK' WHEN (" + effectiveQuantitySql + " > 0 AND " + effectiveQuantitySql + " <= 5) THEN 'LOW_STOCK' ELSE 'IN_STOCK' END AS \"stockStatus\", " +
               "(" + effectiveQuantitySql + " > 0 AND " + effectiveQuantitySql + " <= 5) AS \"lowStock\", " +
               "COALESCE(st.version, 0) AS \"balanceVersion\", p.product_state AS \"pState\", " +
               "p.retail_price AS \"sellPrice\", p.buying_price AS \"buyPrice\", " +
               "CASE WHEN COALESCE(p.retail_price, 0) > 0 THEN ((p.retail_price - COALESCE(p.buying_price, 0))::numeric / p.retail_price::numeric) * 100 ELSE NULL END AS \"marginPct\", " +
               "last_move.last_movement_at AS \"lastMovementAt\", p.updated_at " +
               "FROM " + productTable + " p " +
               "INNER JOIN " + branchProductTable + " ibp ON ibp.product_id = p.product_id AND ibp.branch_id = :branchId AND ibp.is_active = TRUE " +
               "LEFT JOIN " + stockTable + " st ON st.product_id = p.product_id AND st.branch_id = :branchId " +
               serializedStockJoin(unitTable, supplierTable) +
               "LEFT JOIN LATERAL (SELECT MAX(l.created_at) AS last_movement_at FROM " + ledgerTable +
               " l WHERE l.branch_id = :branchId AND l.product_id = p.product_id) last_move ON TRUE " +
               "LEFT JOIN " + supplierTable + " s ON s.\"supplierId\" = ibp.default_supplier_id";
    }

    private static String effectiveQuantitySql(String productAlias, String stockAlias, String serializedAlias) {
        return "CASE WHEN COALESCE(" + productAlias + ".tracking_type, 'QUANTITY') IN ('IMEI', 'SERIAL') " +
                "THEN COALESCE(" + serializedAlias + ".available_quantity, 0) " +
                "ELSE COALESCE(" + stockAlias + ".quantity, 0) END";
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static int resolveLowStockThreshold(InventoryCatalogFilters filters) {
        if (filters == null || filters.getLowStockThreshold() == null || filters.getLowStockThreshold() < 0) {
            return 5;
        }
        return filters.getLowStockThreshold();
    }

    private static String buildLowStockCondition(String effectiveQuantitySql,
                                                 String productAlias,
                                                 boolean includeOutOfStockInLowStock,
                                                 boolean excludeSerializedFromLowStock) {
        List<String> conditions = new ArrayList<>();
        conditions.add(effectiveQuantitySql + " <= :lowStockThreshold");
        if (!includeOutOfStockInLowStock) {
            conditions.add(effectiveQuantitySql + " > 0");
        }
        if (excludeSerializedFromLowStock) {
            conditions.add("COALESCE(" + productAlias + ".tracking_type, 'QUANTITY') NOT IN ('IMEI', 'SERIAL')");
        }
        return "(" + String.join(" AND ", conditions) + ")";
    }

    private static boolean isLowStockItem(InventoryCatalogItem item,
                                          int lowStockThreshold,
                                          boolean includeOutOfStockInLowStock,
                                          boolean excludeSerializedFromLowStock) {
        if (item == null) {
            return false;
        }
        String trackingType = item.getTrackingType() == null ? "QUANTITY" : item.getTrackingType().trim().toUpperCase();
        if (excludeSerializedFromLowStock && ("IMEI".equals(trackingType) || "SERIAL".equals(trackingType))) {
            return false;
        }
        int quantity = item.getQuantityOnHand();
        if (!includeOutOfStockInLowStock && quantity <= 0) {
            return false;
        }
        return quantity <= lowStockThreshold;
    }

    private static String serializedStockJoin(String unitTable, String supplierTable) {
        return "LEFT JOIN ( " +
                "SELECT product_id, " +
                "COUNT(*) FILTER (WHERE status = 'AVAILABLE') AS available_quantity, " +
                "ARRAY_AGG(product_unit_id ORDER BY product_unit_id) FILTER (WHERE status = 'AVAILABLE') AS product_unit_ids, " +
                "ARRAY_AGG(COALESCE(NULLIF(imei, ''), NULLIF(serial_number, ''), unit_identifier) ORDER BY product_unit_id) " +
                "FILTER (WHERE status = 'AVAILABLE') AS unit_identifiers, " +
                "ARRAY_AGG(unit.acquisition_cost ORDER BY product_unit_id) FILTER (WHERE status = 'AVAILABLE') AS unit_costs, " +
                "ARRAY_AGG(COALESCE(unit.supplier_id, 0)::bigint ORDER BY product_unit_id) FILTER (WHERE status = 'AVAILABLE') AS unit_supplier_ids, " +
                "ARRAY_AGG(COALESCE(unit_supplier.\"SupplierName\", '') ORDER BY product_unit_id) FILTER (WHERE status = 'AVAILABLE') AS unit_supplier_names " +
                "FROM " + unitTable + " unit " +
                "LEFT JOIN " + supplierTable + " unit_supplier ON unit_supplier.\"supplierId\" = unit.supplier_id " +
                "WHERE unit.branch_id = :branchId " +
                "GROUP BY unit.product_id " +
                ") serialized_stock ON serialized_stock.product_id = p.product_id ";
    }
}
