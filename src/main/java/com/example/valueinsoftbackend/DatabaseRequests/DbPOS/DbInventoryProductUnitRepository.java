package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import com.example.valueinsoftbackend.Model.Inventory.ProductUnit;
import com.example.valueinsoftbackend.Model.Inventory.ProductUnitStatus;
import com.example.valueinsoftbackend.Model.Inventory.TrackingType;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

@Repository
public class DbInventoryProductUnitRepository {

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private static final RowMapper<ProductUnit> PRODUCT_UNIT_ROW_MAPPER = (rs, rowNum) -> new ProductUnit(
            rs.getLong("product_unit_id"),
            rs.getLong("company_id"),
            rs.getLong("branch_id"),
            rs.getLong("product_id"),
            TrackingType.valueOf(rs.getString("tracking_type")),
            rs.getString("unit_identifier"),
            rs.getString("imei"),
            rs.getString("serial_number"),
            ProductUnitStatus.valueOf(rs.getString("status")),
            rs.getString("condition_code"),
            rs.getString("condition_notes"),
            rs.getBigDecimal("acquisition_cost"),
            getLongOrNull(rs, "supplier_id"),
            rs.getString("source_party_type"),
            getLongOrNull(rs, "source_client_id"),
            rs.getString("purchase_reference_type"),
            rs.getString("purchase_reference_id"),
            getLongOrNull(rs, "purchase_line_id"),
            getLongOrNull(rs, "sale_order_id"),
            getLongOrNull(rs, "sale_order_detail_id"),
            getLongOrNull(rs, "customer_id"),
            getLongOrNull(rs, "current_transfer_id"),
            rs.getTimestamp("received_at"),
            rs.getTimestamp("sold_at"),
            rs.getTimestamp("returned_at"),
            rs.getTimestamp("status_updated_at"),
            rs.getTimestamp("created_at"),
            rs.getTimestamp("updated_at"),
            rs.getLong("version"),
            rs.getString("template_key_override"),
            readJsonObject(rs, "attribute_overrides"),
            rs.getString("template_override_updated_by"),
            rs.getTimestamp("template_override_updated_at")
    );

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public DbInventoryProductUnitRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // The unique indexes protect individual columns. Serialize identifier writes
    // within a tenant to also prevent an IMEI matching another unit's serial.
    private void checkScanSlots(long companyId, long excludedId, String primary, String imei, String serial) {
        var params = new MapSqlParameterSource("tenant", companyId)
                .addValue("excluded", excludedId).addValue("primaryCode", primary)
                .addValue("imei", imei).addValue("serial", serial);
        jdbcTemplate.queryForList("SELECT pg_advisory_xact_lock(73142, CAST(:tenant AS integer))", params);
        String sql = """
                SELECT EXISTS (SELECT 1 FROM %s
                  WHERE product_unit_id <> :excluded AND (
                    lower(serial_number) IN (lower(:primaryCode),lower(:imei),lower(:serial))
                    OR lower(imei) IN (lower(:primaryCode),lower(:imei),lower(:serial))
                    OR lower(unit_identifier) IN (lower(:primaryCode),lower(:imei),lower(:serial))))
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));
        if (Boolean.TRUE.equals(jdbcTemplate.queryForObject(sql, params, Boolean.class))) {
            throw new org.springframework.dao.DuplicateKeyException("Scan code already belongs to another unit");
        }
    }

    public long insertProductUnit(ProductUnit productUnit) {
        checkScanSlots(productUnit.getCompanyId(), 0, productUnit.getUnitIdentifier(), productUnit.getImei(), productUnit.getSerialNumber());
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, product_id, tracking_type, unit_identifier,
                    imei, serial_number, status, condition_code, condition_notes, acquisition_cost, supplier_id,
                    source_party_type, source_client_id,
                    purchase_reference_type, purchase_reference_id, purchase_line_id,
                    received_at, status_updated_at, created_at, updated_at, version,
                    template_key_override, attribute_overrides,
                    template_override_updated_by, template_override_updated_at
                ) VALUES (
                    :companyId, :branchId, :productId, :trackingType, :unitIdentifier,
                    :imei, :serialNumber, :status, :conditionCode, :conditionNotes, :acquisitionCost, :supplierId,
                    :sourcePartyType, :sourceClientId,
                    :purchaseReferenceType, :purchaseReferenceId, :purchaseLineId,
                    :receivedAt, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0,
                    :templateKeyOverride, CAST(:attributeOverrides AS jsonb),
                    :templateOverrideUpdatedBy, :templateOverrideUpdatedAt
                )
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(productUnit.getCompanyId()));

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(sql, toInsertParams(productUnit), keyHolder, new String[]{"product_unit_id"});
        if (keyHolder.getKey() == null) {
            throw new IllegalStateException("Product unit insert did not return product_unit_id");
        }
        return keyHolder.getKey().longValue();
    }

    public Optional<ProductUnit> findById(long companyId, long productUnitId) {
        String sql = """
                SELECT *
                FROM %s
                WHERE company_id = :companyId
                  AND product_unit_id = :productUnitId
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(
                    sql,
                    new MapSqlParameterSource()
                            .addValue("companyId", companyId)
                            .addValue("productUnitId", productUnitId),
                    PRODUCT_UNIT_ROW_MAPPER
            ));
        } catch (EmptyResultDataAccessException exception) {
            return Optional.empty();
        }
    }

    public Optional<ProductUnit> findByScanCode(long companyId, long branchId, String scanCode) {
        String sql = """
                SELECT *
                FROM %s
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND (
                    lower(unit_identifier) = lower(:scanCode)
                    OR lower(imei) = lower(:scanCode)
                    OR lower(serial_number) = lower(:scanCode)
                  )
                ORDER BY product_unit_id DESC
                LIMIT 1
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(
                    sql,
                    new MapSqlParameterSource()
                            .addValue("companyId", companyId)
                            .addValue("branchId", branchId)
                            .addValue("scanCode", scanCode),
                    PRODUCT_UNIT_ROW_MAPPER
            ));
        } catch (EmptyResultDataAccessException exception) {
            return Optional.empty();
        }
    }

    public Optional<ProductUnit> findByCompanyScanCode(long companyId, String scanCode) {
        String sql = """
                SELECT *
                FROM %s
                WHERE company_id = :companyId
                  AND (
                    lower(unit_identifier) = lower(:scanCode)
                    OR lower(imei) = lower(:scanCode)
                    OR lower(serial_number) = lower(:scanCode)
                  )
                ORDER BY product_unit_id DESC
                LIMIT 1
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(
                    sql,
                    new MapSqlParameterSource()
                            .addValue("companyId", companyId)
                            .addValue("scanCode", scanCode),
                    PRODUCT_UNIT_ROW_MAPPER
            ));
        } catch (EmptyResultDataAccessException exception) {
            return Optional.empty();
        }
    }

    public Optional<ProductUnit> findAvailableForSaleForUpdate(long companyId,
                                                               long branchId,
                                                               long productId,
                                                               long productUnitId) {
        String sql = """
                SELECT *
                FROM %s
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND product_unit_id = :productUnitId
                  AND status = 'AVAILABLE'
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(
                    sql,
                    new MapSqlParameterSource()
                            .addValue("companyId", companyId)
                            .addValue("branchId", branchId)
                            .addValue("productId", productId)
                            .addValue("productUnitId", productUnitId),
                    PRODUCT_UNIT_ROW_MAPPER
            ));
        } catch (EmptyResultDataAccessException exception) {
            return Optional.empty();
        }
    }

    public int markSold(long companyId,
                        long branchId,
                        long productId,
                        long productUnitId,
                        long orderId,
                        Long orderDetailId,
                        Long customerId) {
        String sql = """
                UPDATE %s
                SET status = 'SOLD',
                    sale_order_id = :orderId,
                    sale_order_detail_id = :orderDetailId,
                    customer_id = :customerId,
                    sold_at = CURRENT_TIMESTAMP,
                    status_updated_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND product_unit_id = :productUnitId
                  AND status = 'AVAILABLE'
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        return jdbcTemplate.update(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("branchId", branchId)
                        .addValue("productId", productId)
                        .addValue("productUnitId", productUnitId)
                        .addValue("orderId", orderId)
                        .addValue("orderDetailId", orderDetailId)
                        .addValue("customerId", customerId)
        );
    }

    public int updateStatus(long companyId,
                            long branchId,
                            long productUnitId,
                            ProductUnitStatus fromStatus,
                            ProductUnitStatus toStatus,
                            Long toBranchId) {
        String sql = """
                UPDATE %s
                SET status = :toStatus,
                    branch_id = COALESCE(:toBranchId, branch_id),
                    returned_at = CASE WHEN :toStatus = 'RETURNED' THEN CURRENT_TIMESTAMP ELSE returned_at END,
                    status_updated_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_unit_id = :productUnitId
                  AND status = :fromStatus
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        return jdbcTemplate.update(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("branchId", branchId)
                        .addValue("productUnitId", productUnitId)
                        .addValue("fromStatus", fromStatus.name())
                        .addValue("toStatus", toStatus.name())
                        .addValue("toBranchId", toBranchId)
        );
    }

    public int reactivateForStockIn(ProductUnit productUnit, ProductUnitStatus fromStatus) {
        checkScanSlots(productUnit.getCompanyId(), productUnit.getProductUnitId(), productUnit.getUnitIdentifier(), productUnit.getImei(), productUnit.getSerialNumber());
        String sql = """
                UPDATE %s
                SET branch_id = :branchId,
                    product_id = :productId,
                    tracking_type = :trackingType,
                    unit_identifier = :unitIdentifier,
                    imei = :imei,
                    serial_number = :serialNumber,
                    status = 'AVAILABLE',
                    condition_code = :conditionCode,
                    condition_notes = :conditionNotes,
                    acquisition_cost = :acquisitionCost,
                    supplier_id = :supplierId,
                    source_party_type = :sourcePartyType,
                    source_client_id = :sourceClientId,
                    purchase_reference_type = :purchaseReferenceType,
                    purchase_reference_id = :purchaseReferenceId,
                    purchase_line_id = :purchaseLineId,
                    template_key_override = :templateKeyOverride,
                    attribute_overrides = CAST(:attributeOverrides AS jsonb),
                    template_override_updated_by = :templateOverrideUpdatedBy,
                    template_override_updated_at = :templateOverrideUpdatedAt,
                    sale_order_id = NULL,
                    sale_order_detail_id = NULL,
                    customer_id = NULL,
                    current_transfer_id = NULL,
                    received_at = COALESCE(:receivedAt, CURRENT_TIMESTAMP),
                    sold_at = NULL,
                    returned_at = NULL,
                    status_updated_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE company_id = :companyId
                  AND product_unit_id = :productUnitId
                  AND status = :fromStatus
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(productUnit.getCompanyId()));

        return jdbcTemplate.update(
                sql,
                toInsertParams(productUnit)
                        .addValue("productUnitId", productUnit.getProductUnitId())
                        .addValue("fromStatus", fromStatus.name())
        );
    }

    /**
     * Corrects the identifier of an existing serialized unit. Only units that are
     * still AVAILABLE in the given branch/product can be edited, protecting sold or
     * transferred units from silent identifier changes. Uniqueness is enforced by the
     * table's unique index (a collision surfaces as a DuplicateKeyException).
     */
    public int updateUnitIdentifier(long companyId,
                                    long branchId,
                                    long productId,
                                    long productUnitId,
                                    String imei,
                                    String serialNumber,
                                    String unitIdentifier,
                                    String conditionCode) {
        checkScanSlots(companyId, productUnitId, unitIdentifier, imei, serialNumber);
        String sql = """
                UPDATE %s
                SET imei = :imei,
                    serial_number = :serialNumber,
                    unit_identifier = :unitIdentifier,
                    condition_code = COALESCE(:conditionCode, condition_code),
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND product_unit_id = :productUnitId
                  AND status = 'AVAILABLE'
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        return jdbcTemplate.update(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("branchId", branchId)
                        .addValue("productId", productId)
                        .addValue("productUnitId", productUnitId)
                        .addValue("imei", imei)
                        .addValue("serialNumber", serialNumber)
                        .addValue("unitIdentifier", unitIdentifier)
                        .addValue("conditionCode", conditionCode)
        );
    }

    public int updateUnitCondition(long companyId, long productUnitId, String conditionCode) {
        String sql = """
                UPDATE %s
                SET condition_code = :conditionCode,
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE company_id = :companyId
                  AND product_unit_id = :productUnitId
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));
        return jdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("productUnitId", productUnitId)
                .addValue("conditionCode", conditionCode));
    }

    public int updateUnitTemplateOverride(long companyId,
                                          long branchId,
                                          long productId,
                                          long productUnitId,
                                          long expectedVersion,
                                          String templateKeyOverride,
                                          String attributeOverridesJson,
                                          String actorName) {
        String sql = """
                UPDATE %s
                SET template_key_override = :templateKeyOverride,
                    attribute_overrides = CAST(:attributeOverrides AS jsonb),
                    template_override_updated_by = :actorName,
                    template_override_updated_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND product_unit_id = :productUnitId
                  AND status = 'AVAILABLE'
                  AND version = :expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));
        return jdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("branchId", branchId)
                .addValue("productId", productId)
                .addValue("productUnitId", productUnitId)
                .addValue("expectedVersion", expectedVersion)
                .addValue("templateKeyOverride", templateKeyOverride)
                .addValue("attributeOverrides", attributeOverridesJson)
                .addValue("actorName", actorName));
    }

    public void insertTemplateOverrideAudit(long companyId,
                                            long branchId,
                                            long productId,
                                            long productUnitId,
                                            String oldTemplateKeyOverride,
                                            String newTemplateKeyOverride,
                                            String oldAttributeOverridesJson,
                                            String newAttributeOverridesJson,
                                            String actorName) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, product_id, product_unit_id,
                    old_template_key_override, new_template_key_override,
                    old_attribute_overrides, new_attribute_overrides,
                    actor_name, created_at
                ) VALUES (
                    :companyId, :branchId, :productId, :productUnitId,
                    :oldTemplateKeyOverride, :newTemplateKeyOverride,
                    CAST(:oldAttributeOverrides AS jsonb), CAST(:newAttributeOverrides AS jsonb),
                    :actorName, CURRENT_TIMESTAMP
                )
                """.formatted(TenantSqlIdentifiers.inventoryUnitTemplateAuditTable(companyId));
        jdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("branchId", branchId)
                .addValue("productId", productId)
                .addValue("productUnitId", productUnitId)
                .addValue("oldTemplateKeyOverride", oldTemplateKeyOverride)
                .addValue("newTemplateKeyOverride", newTemplateKeyOverride)
                .addValue("oldAttributeOverrides", oldAttributeOverridesJson)
                .addValue("newAttributeOverrides", newAttributeOverridesJson)
                .addValue("actorName", actorName));
    }

    public void insertConditionAudit(long companyId,
                                     long branchId,
                                     Long productUnitId,
                                     Long stockLedgerId,
                                     String oldConditionCode,
                                     String newConditionCode,
                                     String reason,
                                     String actorName) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, product_unit_id, stock_ledger_id,
                    old_condition_code, new_condition_code, reason, actor_name, created_at
                ) VALUES (
                    :companyId, :branchId, :productUnitId, :stockLedgerId,
                    :oldConditionCode, :newConditionCode, :reason, :actorName, CURRENT_TIMESTAMP
                )
                """.formatted(TenantSqlIdentifiers.inventoryUnitConditionAuditTable((int) companyId));
        jdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("branchId", branchId)
                .addValue("productUnitId", productUnitId)
                .addValue("stockLedgerId", stockLedgerId)
                .addValue("oldConditionCode", oldConditionCode)
                .addValue("newConditionCode", newConditionCode)
                .addValue("reason", reason)
                .addValue("actorName", actorName));
    }

    public long countAvailableByProduct(long companyId, long branchId, long productId) {
        String sql = """
                SELECT COUNT(*)
                FROM %s
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND status = 'AVAILABLE'
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        Long count = jdbcTemplate.queryForObject(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("branchId", branchId)
                        .addValue("productId", productId),
                Long.class
        );
        return count == null ? 0 : count;
    }

    public List<ProductUnit> listByProductBranchAndStatus(long companyId,
                                                          long branchId,
                                                          long productId,
                                                          ProductUnitStatus status) {
        String sql = """
                SELECT *
                FROM %s
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND (CAST(:status AS text) IS NULL OR status = CAST(:status AS text))
                ORDER BY product_unit_id DESC
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        return jdbcTemplate.query(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("branchId", branchId)
                        .addValue("productId", productId)
                        .addValue("status", status == null ? null : status.name()),
                PRODUCT_UNIT_ROW_MAPPER
        );
    }

    public List<ProductUnit> findBySaleOrderDetail(long companyId,
                                                   long branchId,
                                                   long productId,
                                                   long saleOrderDetailId) {
        String sql = """
                SELECT *
                FROM %s
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND sale_order_detail_id = :saleOrderDetailId
                ORDER BY product_unit_id ASC
                """.formatted(TenantSqlIdentifiers.inventoryProductUnitTable(companyId));

        return jdbcTemplate.query(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("branchId", branchId)
                        .addValue("productId", productId)
                        .addValue("saleOrderDetailId", saleOrderDetailId),
                PRODUCT_UNIT_ROW_MAPPER
        );
    }

    private MapSqlParameterSource toInsertParams(ProductUnit productUnit) {
        TrackingType trackingType = TrackingType.defaultIfNull(productUnit.getTrackingType());
        ProductUnitStatus status = productUnit.getStatus() == null ? ProductUnitStatus.AVAILABLE : productUnit.getStatus();
        Timestamp receivedAt = productUnit.getReceivedAt() == null
                ? new Timestamp(System.currentTimeMillis())
                : productUnit.getReceivedAt();

        return new MapSqlParameterSource()
                .addValue("companyId", productUnit.getCompanyId())
                .addValue("branchId", productUnit.getBranchId())
                .addValue("productId", productUnit.getProductId())
                .addValue("trackingType", trackingType.name())
                .addValue("unitIdentifier", productUnit.getUnitIdentifier())
                .addValue("imei", productUnit.getImei())
                .addValue("serialNumber", productUnit.getSerialNumber())
                .addValue("status", status.name())
                .addValue("conditionCode", productUnit.getConditionCode() == null ? "NEW" : productUnit.getConditionCode())
                .addValue("conditionNotes", productUnit.getConditionNotes())
                .addValue("acquisitionCost", productUnit.getAcquisitionCost() == null ? java.math.BigDecimal.ZERO : productUnit.getAcquisitionCost())
                .addValue("supplierId", productUnit.getSupplierId())
                .addValue("sourcePartyType", productUnit.getSourcePartyType() == null ? "SUPPLIER" : productUnit.getSourcePartyType())
                .addValue("sourceClientId", productUnit.getSourceClientId())
                .addValue("purchaseReferenceType", productUnit.getPurchaseReferenceType())
                .addValue("purchaseReferenceId", productUnit.getPurchaseReferenceId())
                .addValue("purchaseLineId", productUnit.getPurchaseLineId())
                .addValue("receivedAt", receivedAt)
                .addValue("templateKeyOverride", productUnit.getTemplateKeyOverride())
                .addValue("attributeOverrides", productUnit.getAttributeOverrides() == null
                        ? "{}"
                        : productUnit.getAttributeOverrides().toString())
                .addValue("templateOverrideUpdatedBy", productUnit.getTemplateOverrideUpdatedBy())
                .addValue("templateOverrideUpdatedAt", productUnit.getTemplateOverrideUpdatedAt());
    }

    private static Long getLongOrNull(ResultSet rs, String columnName) throws SQLException {
        long value = rs.getLong(columnName);
        return rs.wasNull() ? null : value;
    }

    private static JsonNode readJsonObject(ResultSet rs, String columnName) throws SQLException {
        String value = rs.getString(columnName);
        if (value == null || value.isBlank()) {
            return JSON_MAPPER.createObjectNode();
        }
        try {
            JsonNode parsed = JSON_MAPPER.readTree(value);
            return parsed != null && parsed.isObject() ? parsed : JSON_MAPPER.createObjectNode();
        } catch (Exception exception) {
            throw new SQLException("Invalid JSON object in " + columnName, exception);
        }
    }
}
