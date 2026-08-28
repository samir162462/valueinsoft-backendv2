package com.example.valueinsoftbackend.DatabaseRequests.InventoryOperation;

import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentStatus;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentType;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationModels;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryQuantityDirection;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Repository
public class DbInventoryOperationRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public DbInventoryOperationRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void claimCommand(int companyId,
                             int branchId,
                             Long documentId,
                             String commandType,
                             String idempotencyKey,
                             String requestHash,
                             String actorName) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, document_id, command_type, idempotency_key,
                    request_hash, status, created_by, created_at
                ) VALUES (
                    :companyId, :branchId, :documentId, :commandType, :idempotencyKey,
                    :requestHash, 'PENDING', :actorName, NOW()
                )
                ON CONFLICT (company_id, branch_id, command_type, idempotency_key) DO NOTHING
                """.formatted(TenantSqlIdentifiers.inventoryDocumentCommandTable(companyId));
        jdbc.update(sql, scope(companyId, branchId)
                .addValue("documentId", documentId)
                .addValue("commandType", commandType)
                .addValue("idempotencyKey", idempotencyKey)
                .addValue("requestHash", requestHash)
                .addValue("actorName", actorName));
    }

    public Optional<CommandRecord> findCommandForUpdate(int companyId,
                                                         int branchId,
                                                         String commandType,
                                                         String idempotencyKey) {
        String sql = """
                SELECT command_id, document_id, request_hash, status, response_payload
                FROM %s
                WHERE company_id = :companyId AND branch_id = :branchId
                  AND command_type = :commandType AND idempotency_key = :idempotencyKey
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryDocumentCommandTable(companyId));
        List<CommandRecord> rows = jdbc.query(sql, scope(companyId, branchId)
                        .addValue("commandType", commandType)
                        .addValue("idempotencyKey", idempotencyKey),
                (rs, rowNum) -> new CommandRecord(
                        rs.getLong("command_id"),
                        nullableLong(rs, "document_id"),
                        rs.getString("request_hash"),
                        rs.getString("status"),
                        json(rs.getObject("response_payload"))));
        return rows.stream().findFirst();
    }

    public int completeCommand(int companyId, long commandId, long documentId, JsonNode response) {
        String sql = """
                UPDATE %s
                SET document_id = :documentId, status = 'COMPLETED',
                    response_payload = CAST(:response AS jsonb), completed_at = NOW()
                WHERE company_id = :companyId AND command_id = :commandId AND status = 'PENDING'
                """.formatted(TenantSqlIdentifiers.inventoryDocumentCommandTable(companyId));
        return jdbc.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("commandId", commandId)
                .addValue("documentId", documentId)
                .addValue("response", response.toString()));
    }

    public String nextDocumentNumber(int companyId,
                                     int branchId,
                                     InventoryDocumentType type,
                                     LocalDate documentDate) {
        String sql = """
                INSERT INTO %s AS seq (
                    company_id, branch_id, document_type, period_year,
                    last_number, version, created_at, updated_at
                ) VALUES (
                    :companyId, :branchId, :documentType, :periodYear, 1, 0, NOW(), NOW()
                )
                ON CONFLICT (company_id, branch_id, document_type, period_year)
                DO UPDATE SET last_number = seq.last_number + 1,
                              version = seq.version + 1,
                              updated_at = NOW()
                RETURNING last_number
                """.formatted(TenantSqlIdentifiers.inventoryDocumentNumberSequenceTable(companyId));
        long number = jdbc.queryForObject(sql, scope(companyId, branchId)
                .addValue("documentType", type.name())
                .addValue("periodYear", documentDate.getYear()), Long.class);
        return "%s-%04d-%d-%06d".formatted(
                type.numberPrefix(), documentDate.getYear(), branchId, number);
    }

    public long insertDocument(int companyId,
                               int branchId,
                               String documentNumber,
                               InventoryDocumentType type,
                               boolean approvalRequired,
                               Integer sourceBranchId,
                               Integer destinationBranchId,
                               LocalDate documentDate,
                               String partyType,
                               Long partyId,
                               String currencyCode,
                               String notes,
                               String actorName) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, document_number, document_type, status,
                    approval_required, source_branch_id, destination_branch_id,
                    document_date, party_type, party_id, currency_code, notes,
                    created_by, created_at, updated_at, version
                ) VALUES (
                    :companyId, :branchId, :documentNumber, :documentType, 'DRAFT',
                    :approvalRequired, :sourceBranchId, :destinationBranchId,
                    :documentDate, :partyType, :partyId, :currencyCode, :notes,
                    :actorName, NOW(), NOW(), 0
                )
                """.formatted(TenantSqlIdentifiers.inventoryDocumentTable(companyId));
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(sql, scope(companyId, branchId)
                        .addValue("documentNumber", documentNumber)
                        .addValue("documentType", type.name())
                        .addValue("approvalRequired", approvalRequired)
                        .addValue("sourceBranchId", sourceBranchId)
                        .addValue("destinationBranchId", destinationBranchId)
                        .addValue("documentDate", documentDate)
                        .addValue("partyType", partyType)
                        .addValue("partyId", partyId)
                        .addValue("currencyCode", currencyCode)
                        .addValue("notes", notes)
                        .addValue("actorName", actorName),
                keys, new String[]{"document_id"});
        Number key = keys.getKey();
        return key == null ? 0 : key.longValue();
    }

    public Map<Long, String> findProductBaseUoms(int companyId, Set<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        String sql = """
                SELECT product_id, base_uom_code
                FROM %s
                WHERE company_id = :companyId AND product_id IN (:productIds)
                """.formatted(TenantSqlIdentifiers.inventoryProductTable(companyId));
        Map<Long, String> result = new java.util.HashMap<>();
        jdbc.query(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("productIds", productIds),
                (rs, rowNum) -> Map.entry(
                        rs.getLong("product_id"),
                        rs.getString("base_uom_code")))
                .forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(result);
    }

    public void insertLine(int companyId,
                           long documentId,
                           int lineNumber,
                           InventoryOperationModels.LineRequest line,
                           InventoryQuantityDirection direction,
                           String uomCode,
                           JsonNode metadata) {
        String sql = """
                INSERT INTO %s (
                    company_id, document_id, line_number, product_id, quantity_direction,
                    requested_quantity, processed_quantity, uom_code,
                    reason_code, metadata, created_at, updated_at, version
                ) VALUES (
                    :companyId, :documentId, :lineNumber, :productId, :direction,
                    :requestedQuantity, 0, :uomCode,
                    :reasonCode, CAST(:metadata AS jsonb), NOW(), NOW(), 0
                )
                """.formatted(TenantSqlIdentifiers.inventoryDocumentLineTable(companyId));
        jdbc.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("documentId", documentId)
                .addValue("lineNumber", lineNumber)
                .addValue("productId", line.productId())
                .addValue("direction", direction.name())
                .addValue("requestedQuantity", line.requestedQuantity())
                .addValue("uomCode", uomCode)
                .addValue("reasonCode", blankToNull(line.reasonCode()))
                .addValue("metadata", metadata.toString()));
    }

    public Optional<PostingHeader> findPostingHeaderForUpdate(int companyId,
                                                               int branchId,
                                                               long documentId) {
        String sql = """
                SELECT document_id, document_number, document_type, status,
                       approval_required, company_id, branch_id, source_branch_id,
                       destination_branch_id, document_date, party_type, party_id,
                       currency_code, notes, completion_snapshot,
                       backorder_of_document_id, reversal_of_document_id, version
                FROM %s
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND document_id = :documentId
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryDocumentTable(companyId));
        List<PostingHeader> rows = jdbc.query(
                sql,
                scope(companyId, branchId).addValue("documentId", documentId),
                (rs, rowNum) -> new PostingHeader(
                        rs.getLong("document_id"),
                        rs.getString("document_number"),
                        InventoryDocumentType.valueOf(rs.getString("document_type")),
                        InventoryDocumentStatus.valueOf(rs.getString("status")),
                        rs.getBoolean("approval_required"),
                        rs.getInt("company_id"),
                        rs.getInt("branch_id"),
                        nullableInteger(rs, "source_branch_id"),
                        nullableInteger(rs, "destination_branch_id"),
                        rs.getObject("document_date", LocalDate.class),
                        rs.getString("party_type"),
                        nullableLong(rs, "party_id"),
                        rs.getString("currency_code"),
                        rs.getString("notes"),
                        json(rs.getObject("completion_snapshot")),
                        nullableLong(rs, "backorder_of_document_id"),
                        nullableLong(rs, "reversal_of_document_id"),
                        rs.getLong("version")));
        return rows.stream().findFirst();
    }

    public List<PostingLine> findPostingLinesForUpdate(int companyId, long documentId) {
        String sql = """
                SELECT document_line_id, line_number, product_id, quantity_direction,
                       requested_quantity, processed_quantity, uom_code, unit_cost,
                       reason_code, source_document_line_id, metadata, version
                FROM %s
                WHERE company_id = :companyId AND document_id = :documentId
                ORDER BY line_number, document_line_id
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryDocumentLineTable(companyId));
        return jdbc.query(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("documentId", documentId),
                (rs, rowNum) -> new PostingLine(
                        rs.getLong("document_line_id"),
                        rs.getInt("line_number"),
                        rs.getLong("product_id"),
                        InventoryQuantityDirection.valueOf(rs.getString("quantity_direction")),
                        rs.getBigDecimal("requested_quantity"),
                        rs.getBigDecimal("processed_quantity"),
                        rs.getString("uom_code"),
                        rs.getBigDecimal("unit_cost"),
                        rs.getString("reason_code"),
                        nullableLong(rs, "source_document_line_id"),
                        json(rs.getObject("metadata")),
                        rs.getLong("version")));
    }

    public List<ProductLock> lockProducts(int companyId, Set<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        String sql = """
                SELECT product_id, COALESCE(tracking_type, 'QUANTITY') AS tracking_type,
                       lifecycle_status, track_inventory, buying_price
                FROM %s
                WHERE company_id = :companyId AND product_id IN (:productIds)
                ORDER BY product_id
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryProductTable(companyId));
        return jdbc.query(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("productIds", productIds),
                (rs, rowNum) -> new ProductLock(
                        rs.getLong("product_id"),
                        rs.getString("tracking_type"),
                        rs.getString("lifecycle_status"),
                        rs.getBoolean("track_inventory"),
                        rs.getBigDecimal("buying_price")));
    }

    public List<BranchEligibility> lockBranchEligibility(int companyId,
                                                         Set<Integer> branchIds,
                                                         Set<Long> productIds) {
        if (branchIds.isEmpty() || productIds.isEmpty()) {
            return List.of();
        }
        String sql = """
                SELECT branch_id, product_id, is_active
                FROM %s
                WHERE branch_id IN (:branchIds) AND product_id IN (:productIds)
                ORDER BY branch_id, product_id
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryBranchProductTable(companyId));
        return jdbc.query(
                sql,
                new MapSqlParameterSource()
                        .addValue("branchIds", branchIds)
                        .addValue("productIds", productIds),
                (rs, rowNum) -> new BranchEligibility(
                        rs.getInt("branch_id"),
                        rs.getLong("product_id"),
                        rs.getBoolean("is_active")));
    }

    public void ensureBalance(int companyId, int branchId, long productId) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, product_id, quantity,
                    reserved_qty, updated_at, version
                ) VALUES (
                    :companyId, :branchId, :productId, 0, 0, NOW(), 0
                )
                ON CONFLICT (branch_id, product_id) DO NOTHING
                """.formatted(TenantSqlIdentifiers.inventoryBranchStockBalanceTable(companyId));
        jdbc.update(sql, scope(companyId, branchId).addValue("productId", productId));
    }

    public Optional<BalanceLock> lockBalance(int companyId, int branchId, long productId) {
        String sql = """
                SELECT branch_id, product_id, quantity, reserved_qty, version
                FROM %s
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryBranchStockBalanceTable(companyId));
        List<BalanceLock> rows = jdbc.query(
                sql,
                scope(companyId, branchId).addValue("productId", productId),
                (rs, rowNum) -> new BalanceLock(
                        rs.getInt("branch_id"),
                        rs.getLong("product_id"),
                        rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("reserved_qty"),
                        rs.getLong("version")));
        return rows.stream().findFirst();
    }

    public int updateBalance(int companyId,
                             int branchId,
                             long productId,
                             BigDecimal delta,
                             long expectedVersion) {
        String sql = """
                UPDATE %s
                SET quantity = quantity + :delta,
                    version = version + 1,
                    updated_at = NOW()
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND product_id = :productId
                  AND version = :expectedVersion
                  AND quantity + :delta >= reserved_qty
                """.formatted(TenantSqlIdentifiers.inventoryBranchStockBalanceTable(companyId));
        return jdbc.update(
                sql,
                scope(companyId, branchId)
                        .addValue("productId", productId)
                        .addValue("delta", delta)
                        .addValue("expectedVersion", expectedVersion));
    }

    public int updateProcessedLine(int companyId,
                                   long documentId,
                                   long documentLineId,
                                   BigDecimal processedQuantity,
                                   BigDecimal unitCost,
                                   long expectedVersion) {
        String sql = """
                UPDATE %s
                SET processed_quantity = :processedQuantity,
                    unit_cost = COALESCE(unit_cost, :unitCost),
                    version = version + 1,
                    updated_at = NOW()
                WHERE company_id = :companyId
                  AND document_id = :documentId
                  AND document_line_id = :documentLineId
                  AND version = :expectedVersion
                  AND :processedQuantity >= processed_quantity
                  AND :processedQuantity <= requested_quantity
                """.formatted(TenantSqlIdentifiers.inventoryDocumentLineTable(companyId));
        return jdbc.update(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("documentId", documentId)
                        .addValue("documentLineId", documentLineId)
                        .addValue("processedQuantity", processedQuantity)
                        .addValue("unitCost", unitCost)
                        .addValue("expectedVersion", expectedVersion));
    }

    public long insertLinkedDocument(int companyId,
                                     int branchId,
                                     String documentNumber,
                                     PostingHeader source,
                                     Integer sourceBranchId,
                                     Integer destinationBranchId,
                                     LocalDate documentDate,
                                     Long backorderOfDocumentId,
                                     Long reversalOfDocumentId,
                                     String notes,
                                     String actorName) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, document_number, document_type, status,
                    approval_required, source_branch_id, destination_branch_id,
                    document_date, party_type, party_id, currency_code, notes,
                    backorder_of_document_id, reversal_of_document_id,
                    created_by, created_at, updated_at, version
                ) VALUES (
                    :companyId, :branchId, :documentNumber, :documentType, 'DRAFT',
                    :approvalRequired, :sourceBranchId, :destinationBranchId,
                    :documentDate, :partyType, :partyId, :currencyCode, :notes,
                    :backorderOfDocumentId, :reversalOfDocumentId,
                    :actorName, NOW(), NOW(), 0
                )
                """.formatted(TenantSqlIdentifiers.inventoryDocumentTable(companyId));
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                sql,
                scope(companyId, branchId)
                        .addValue("documentNumber", documentNumber)
                        .addValue("documentType", source.documentType().name())
                        .addValue("approvalRequired", source.approvalRequired())
                        .addValue("sourceBranchId", sourceBranchId)
                        .addValue("destinationBranchId", destinationBranchId)
                        .addValue("documentDate", documentDate)
                        .addValue("partyType", source.partyType())
                        .addValue("partyId", source.partyId())
                        .addValue("currencyCode", source.currencyCode())
                        .addValue("notes", notes)
                        .addValue("backorderOfDocumentId", backorderOfDocumentId)
                        .addValue("reversalOfDocumentId", reversalOfDocumentId)
                        .addValue("actorName", actorName),
                keys,
                new String[]{"document_id"});
        Number key = keys.getKey();
        return key == null ? 0L : key.longValue();
    }

    public long insertLinkedLine(int companyId,
                                 long documentId,
                                 int lineNumber,
                                 PostingLine source,
                                 InventoryQuantityDirection direction,
                                 BigDecimal requestedQuantity,
                                 BigDecimal unitCost,
                                 JsonNode metadata) {
        String sql = """
                INSERT INTO %s (
                    company_id, document_id, line_number, product_id,
                    quantity_direction, requested_quantity, processed_quantity,
                    uom_code, unit_cost, reason_code, source_document_line_id,
                    metadata, created_at, updated_at, version
                ) VALUES (
                    :companyId, :documentId, :lineNumber, :productId,
                    :direction, :requestedQuantity, 0,
                    :uomCode, :unitCost, :reasonCode, :sourceDocumentLineId,
                    CAST(:metadata AS jsonb), NOW(), NOW(), 0
                )
                """.formatted(TenantSqlIdentifiers.inventoryDocumentLineTable(companyId));
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                sql,
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("documentId", documentId)
                        .addValue("lineNumber", lineNumber)
                        .addValue("productId", source.productId())
                        .addValue("direction", direction.name())
                        .addValue("requestedQuantity", requestedQuantity)
                        .addValue("uomCode", source.uomCode())
                        .addValue("unitCost", unitCost)
                        .addValue("reasonCode", source.reasonCode())
                        .addValue("sourceDocumentLineId", source.documentLineId())
                        .addValue("metadata", metadata.toString()),
                keys,
                new String[]{"document_line_id"});
        Number key = keys.getKey();
        return key == null ? 0L : key.longValue();
    }

    public long insertPostingLedger(int companyId,
                                    int branchId,
                                    long productId,
                                    BigDecimal delta,
                                    String movementType,
                                    long documentId,
                                    long documentLineId,
                                    String actorName,
                                    String note,
                                    String idempotencyKey) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, product_id, quantity_delta,
                    movement_type, reference_type, reference_id,
                    actor_name, note, idempotency_key,
                    inventory_document_id, inventory_document_line_id,
                    created_at
                ) VALUES (
                    :companyId, :branchId, :productId, :delta,
                    :movementType, 'INVENTORY_DOCUMENT', :referenceId,
                    :actorName, :note, :idempotencyKey,
                    :documentId, :documentLineId, NOW()
                )
                ON CONFLICT DO NOTHING
                RETURNING stock_ledger_id
                """.formatted(TenantSqlIdentifiers.inventoryStockLedgerTable(companyId));
        List<Long> rows = jdbc.query(
                sql,
                scope(companyId, branchId)
                        .addValue("productId", productId)
                        .addValue("delta", delta)
                        .addValue("movementType", movementType)
                        .addValue("referenceId", Long.toString(documentId))
                        .addValue("actorName", actorName)
                        .addValue("note", note)
                        .addValue("idempotencyKey", idempotencyKey)
                        .addValue("documentId", documentId)
                        .addValue("documentLineId", documentLineId),
                (rs, rowNum) -> rs.getLong("stock_ledger_id"));
        return rows.isEmpty() ? 0L : rows.getFirst();
    }

    public long insertPostingMovement(int companyId,
                                      int branchId,
                                      long productId,
                                      BigDecimal delta,
                                      String movementType,
                                      Integer fromBranchId,
                                      Integer toBranchId,
                                      long documentId,
                                      long documentLineId,
                                      String actorName,
                                      String note,
                                      String idempotencyKey) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, product_id, movement_type,
                    quantity_delta, from_branch_id, to_branch_id,
                    reference_type, reference_id, reference_line_id,
                    actor_name, note, idempotency_key,
                    inventory_document_id, inventory_document_line_id,
                    created_at
                ) VALUES (
                    :companyId, :branchId, :productId, :movementType,
                    :delta, :fromBranchId, :toBranchId,
                    'INVENTORY_DOCUMENT', :referenceId, :documentLineId,
                    :actorName, :note, :idempotencyKey,
                    :documentId, :documentLineId, NOW()
                )
                ON CONFLICT DO NOTHING
                RETURNING stock_movement_id
                """.formatted(TenantSqlIdentifiers.inventoryStockMovementTable(companyId));
        List<Long> rows = jdbc.query(
                sql,
                scope(companyId, branchId)
                        .addValue("productId", productId)
                        .addValue("movementType", movementType)
                        .addValue("delta", delta)
                        .addValue("fromBranchId", fromBranchId)
                        .addValue("toBranchId", toBranchId)
                        .addValue("referenceId", Long.toString(documentId))
                        .addValue("documentLineId", documentLineId)
                        .addValue("actorName", actorName)
                        .addValue("note", note)
                        .addValue("idempotencyKey", idempotencyKey)
                        .addValue("documentId", documentId),
                (rs, rowNum) -> rs.getLong("stock_movement_id"));
        return rows.isEmpty() ? 0L : rows.getFirst();
    }

    public int markCompleted(int companyId,
                             int branchId,
                             long documentId,
                             long expectedVersion,
                             JsonNode snapshot,
                             String actorName) {
        String sql = """
                UPDATE %s
                SET status = 'COMPLETED',
                    completion_snapshot = CAST(:snapshot AS jsonb),
                    completed_by = :actorName,
                    completed_at = NOW(),
                    updated_at = NOW(),
                    version = version + 1
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND document_id = :documentId
                  AND status = 'IN_PROGRESS'
                  AND version = :expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryDocumentTable(companyId));
        return jdbc.update(
                sql,
                scope(companyId, branchId)
                        .addValue("documentId", documentId)
                        .addValue("expectedVersion", expectedVersion)
                        .addValue("snapshot", snapshot.toString())
                        .addValue("actorName", actorName));
    }

    public int markReversed(int companyId,
                            int branchId,
                            long documentId,
                            long expectedVersion,
                            String actorName) {
        String sql = """
                UPDATE %s
                SET status = 'REVERSED',
                    reversed_by = :actorName,
                    reversed_at = NOW(),
                    updated_at = NOW(),
                    version = version + 1
                WHERE company_id = :companyId
                  AND branch_id = :branchId
                  AND document_id = :documentId
                  AND status = 'COMPLETED'
                  AND version = :expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryDocumentTable(companyId));
        return jdbc.update(
                sql,
                scope(companyId, branchId)
                        .addValue("documentId", documentId)
                        .addValue("expectedVersion", expectedVersion)
                        .addValue("actorName", actorName));
    }

    public void insertFinanceOutbox(int companyId,
                                    int branchId,
                                    long documentId,
                                    String eventType,
                                    String idempotencyKey,
                                    JsonNode payload) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, document_id, event_type,
                    idempotency_key, payload, status, attempt_count,
                    next_attempt_at, created_at, updated_at
                ) VALUES (
                    :companyId, :branchId, :documentId, :eventType,
                    :idempotencyKey, CAST(:payload AS jsonb), 'PENDING', 0,
                    NOW(), NOW(), NOW()
                )
                ON CONFLICT (company_id, idempotency_key) DO NOTHING
                """.formatted(TenantSqlIdentifiers.inventoryDocumentFinanceOutboxTable(companyId));
        if (jdbc.update(
                sql,
                scope(companyId, branchId)
                        .addValue("documentId", documentId)
                        .addValue("eventType", eventType)
                        .addValue("idempotencyKey", idempotencyKey)
                        .addValue("payload", payload.toString())) != 1) {
            throw new IllegalStateException("Inventory document finance event already exists");
        }
    }

    public void insertAttachment(int companyId,
                                 long documentId,
                                 InventoryOperationModels.AttachmentRequest attachment,
                                 String actorName) {
        String sql = """
                INSERT INTO %s (
                    company_id, document_id, attachment_type, file_name,
                    file_url, mime_type, created_by, created_at
                ) VALUES (
                    :companyId, :documentId, :attachmentType, :fileName,
                    :fileUrl, :mimeType, :actorName, NOW()
                )
                """.formatted(TenantSqlIdentifiers.inventoryDocumentAttachmentTable(companyId));
        jdbc.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("documentId", documentId)
                .addValue("attachmentType", normalized(attachment.attachmentType(), "DOCUMENT").toUpperCase())
                .addValue("fileName", attachment.fileName().trim())
                .addValue("fileUrl", attachment.fileUrl().trim())
                .addValue("mimeType", blankToNull(attachment.mimeType()))
                .addValue("actorName", actorName));
    }

    public void insertActivity(int companyId,
                               long documentId,
                               String eventType,
                               InventoryDocumentStatus fromStatus,
                               InventoryDocumentStatus toStatus,
                               String actorName,
                               String reason,
                               JsonNode metadata) {
        String sql = """
                INSERT INTO %s (
                    company_id, document_id, event_type, from_status, to_status,
                    actor_name, reason, metadata, created_at
                ) VALUES (
                    :companyId, :documentId, :eventType, :fromStatus, :toStatus,
                    :actorName, :reason, CAST(:metadata AS jsonb), NOW()
                )
                """.formatted(TenantSqlIdentifiers.inventoryDocumentActivityTable(companyId));
        jdbc.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("documentId", documentId)
                .addValue("eventType", eventType)
                .addValue("fromStatus", fromStatus == null ? null : fromStatus.name())
                .addValue("toStatus", toStatus == null ? null : toStatus.name())
                .addValue("actorName", actorName)
                .addValue("reason", blankToNull(reason))
                .addValue("metadata", metadata.toString()));
    }

    public void insertApproval(int companyId,
                               long documentId,
                               String action,
                               InventoryDocumentStatus fromStatus,
                               InventoryDocumentStatus toStatus,
                               String actorName,
                               String reason) {
        String sql = """
                INSERT INTO %s (
                    company_id, document_id, action, from_status, to_status,
                    actor_name, reason, created_at
                ) VALUES (
                    :companyId, :documentId, :action, :fromStatus, :toStatus,
                    :actorName, :reason, NOW()
                )
                """.formatted(TenantSqlIdentifiers.inventoryDocumentApprovalTable(companyId));
        jdbc.update(sql, new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("documentId", documentId)
                .addValue("action", action)
                .addValue("fromStatus", fromStatus == null ? null : fromStatus.name())
                .addValue("toStatus", toStatus.name())
                .addValue("actorName", actorName)
                .addValue("reason", blankToNull(reason)));
    }

    public List<InventoryOperationModels.SummaryResponse> list(int companyId,
                                                               int branchId,
                                                               InventoryDocumentStatus status,
                                                               InventoryDocumentType type,
                                                               String search,
                                                               int page,
                                                               int size) {
        QueryParts query = queryParts(companyId, branchId, status, type, search);
        String sql = summarySelect(companyId) + query.where()
                + " ORDER BY d.document_date DESC, d.document_id DESC LIMIT :size OFFSET :offset";
        long offset = Math.min(1_000_000L, Math.max(0L, (long) page * (long) size));
        return jdbc.query(sql, query.params()
                .addValue("size", size)
                .addValue("offset", offset), this::mapSummary);
    }

    public long count(int companyId,
                      int branchId,
                      InventoryDocumentStatus status,
                      InventoryDocumentType type,
                      String search) {
        QueryParts query = queryParts(companyId, branchId, status, type, search);
        String sql = "SELECT COUNT(*) FROM "
                + TenantSqlIdentifiers.inventoryDocumentTable(companyId) + " d " + query.where();
        Long count = jdbc.queryForObject(sql, query.params(), Long.class);
        return count == null ? 0 : count;
    }

    public Optional<InventoryOperationModels.SummaryResponse> findSummary(int companyId,
                                                                          int branchId,
                                                                          long documentId) {
        String sql = summarySelect(companyId)
                + " WHERE d.company_id = :companyId AND d.branch_id = :branchId"
                + " AND d.document_id = :documentId";
        List<InventoryOperationModels.SummaryResponse> rows = jdbc.query(sql,
                scope(companyId, branchId).addValue("documentId", documentId), this::mapSummary);
        return rows.stream().findFirst();
    }

    public Optional<DocumentHeader> findHeaderForUpdate(int companyId, int branchId, long documentId) {
        String sql = """
                SELECT document_id, status, approval_required, version
                FROM %s
                WHERE company_id = :companyId AND branch_id = :branchId AND document_id = :documentId
                FOR UPDATE
                """.formatted(TenantSqlIdentifiers.inventoryDocumentTable(companyId));
        List<DocumentHeader> rows = jdbc.query(sql,
                scope(companyId, branchId).addValue("documentId", documentId),
                (rs, rowNum) -> new DocumentHeader(
                        rs.getLong("document_id"),
                        InventoryDocumentStatus.valueOf(rs.getString("status")),
                        rs.getBoolean("approval_required"),
                        rs.getLong("version")));
        return rows.stream().findFirst();
    }

    public int transition(int companyId,
                          int branchId,
                          long documentId,
                          InventoryDocumentStatus fromStatus,
                          InventoryDocumentStatus toStatus,
                          long expectedVersion,
                          String commandType,
                          String actorName,
                          String reason) {
        String sql = """
                UPDATE %s
                SET status = :toStatus,
                    submitted_by = CASE WHEN :commandType = 'SUBMIT' THEN :actorName ELSE submitted_by END,
                    submitted_at = CASE WHEN :commandType = 'SUBMIT' THEN NOW() ELSE submitted_at END,
                    approved_by = CASE
                        WHEN :commandType = 'APPROVE'
                          OR (:commandType = 'SUBMIT' AND :toStatus = 'APPROVED')
                        THEN :actorName ELSE approved_by END,
                    approved_at = CASE
                        WHEN :commandType = 'APPROVE'
                          OR (:commandType = 'SUBMIT' AND :toStatus = 'APPROVED')
                        THEN NOW() ELSE approved_at END,
                    started_by = CASE WHEN :commandType = 'START' THEN :actorName ELSE started_by END,
                    started_at = CASE WHEN :commandType = 'START' THEN NOW() ELSE started_at END,
                    cancelled_by = CASE WHEN :commandType = 'CANCEL' THEN :actorName ELSE cancelled_by END,
                    cancelled_at = CASE WHEN :commandType = 'CANCEL' THEN NOW() ELSE cancelled_at END,
                    cancellation_reason = CASE WHEN :commandType = 'CANCEL' THEN :reason ELSE cancellation_reason END,
                    updated_at = NOW(),
                    version = version + 1
                WHERE company_id = :companyId AND branch_id = :branchId AND document_id = :documentId
                  AND status = :fromStatus AND version = :expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryDocumentTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId)
                .addValue("documentId", documentId)
                .addValue("fromStatus", fromStatus.name())
                .addValue("toStatus", toStatus.name())
                .addValue("expectedVersion", expectedVersion)
                .addValue("commandType", commandType)
                .addValue("actorName", actorName)
                .addValue("reason", blankToNull(reason)));
    }

    public List<InventoryOperationModels.LineResponse> findLines(int companyId, long documentId) {
        String sql = """
                SELECT l.document_line_id, l.line_number, l.product_id,
                       COALESCE(NULLIF(p.name_en, ''), NULLIF(p.name_ar, ''), p.product_name) AS product_name,
                       p.sku, COALESCE(p.tracking_type, 'QUANTITY') AS tracking_type,
                       l.quantity_direction, l.uom_code, l.requested_quantity,
                       l.processed_quantity, l.requested_quantity - l.processed_quantity AS remaining_quantity,
                       l.unit_cost, l.reason_code, l.source_document_line_id, l.metadata, l.version
                FROM %s l
                JOIN %s p ON p.product_id = l.product_id
                WHERE l.company_id = :companyId AND l.document_id = :documentId
                ORDER BY l.line_number
                """.formatted(
                TenantSqlIdentifiers.inventoryDocumentLineTable(companyId),
                TenantSqlIdentifiers.inventoryProductTable(companyId));
        return jdbc.query(sql, new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("documentId", documentId),
                (rs, rowNum) -> new InventoryOperationModels.LineResponse(
                        rs.getLong("document_line_id"),
                        rs.getInt("line_number"),
                        rs.getLong("product_id"),
                        rs.getString("product_name"),
                        rs.getString("sku"),
                        rs.getString("tracking_type"),
                        InventoryQuantityDirection.valueOf(rs.getString("quantity_direction")),
                        rs.getString("uom_code"),
                        rs.getBigDecimal("requested_quantity"),
                        rs.getBigDecimal("processed_quantity"),
                        rs.getBigDecimal("remaining_quantity"),
                        rs.getBigDecimal("unit_cost"),
                        rs.getString("reason_code"),
                        nullableLong(rs, "source_document_line_id"),
                        json(rs.getObject("metadata")),
                        rs.getLong("version")));
    }

    public List<InventoryOperationModels.AttachmentResponse> findAttachments(int companyId, long documentId) {
        String sql = """
                SELECT attachment_id, attachment_type, file_name, file_url,
                       mime_type, created_by, created_at
                FROM %s
                WHERE company_id = :companyId AND document_id = :documentId
                ORDER BY created_at, attachment_id
                """.formatted(TenantSqlIdentifiers.inventoryDocumentAttachmentTable(companyId));
        return jdbc.query(sql, new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("documentId", documentId),
                (rs, rowNum) -> new InventoryOperationModels.AttachmentResponse(
                        rs.getLong("attachment_id"),
                        rs.getString("attachment_type"),
                        rs.getString("file_name"),
                        rs.getString("file_url"),
                        rs.getString("mime_type"),
                        rs.getString("created_by"),
                        rs.getObject("created_at", OffsetDateTime.class)));
    }

    public List<InventoryOperationModels.ActivityResponse> findActivity(int companyId, long documentId) {
        String sql = """
                SELECT activity_id, event_type, from_status, to_status,
                       actor_name, reason, metadata, created_at
                FROM %s
                WHERE company_id = :companyId AND document_id = :documentId
                ORDER BY created_at, activity_id
                """.formatted(TenantSqlIdentifiers.inventoryDocumentActivityTable(companyId));
        return jdbc.query(sql, new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("documentId", documentId),
                (rs, rowNum) -> new InventoryOperationModels.ActivityResponse(
                        rs.getLong("activity_id"),
                        rs.getString("event_type"),
                        nullableStatus(rs.getString("from_status")),
                        nullableStatus(rs.getString("to_status")),
                        rs.getString("actor_name"),
                        rs.getString("reason"),
                        json(rs.getObject("metadata")),
                        rs.getObject("created_at", OffsetDateTime.class)));
    }

    private QueryParts queryParts(int companyId,
                                  int branchId,
                                  InventoryDocumentStatus status,
                                  InventoryDocumentType type,
                                  String search) {
        StringBuilder where = new StringBuilder(
                " WHERE d.company_id = :companyId AND d.branch_id = :branchId");
        MapSqlParameterSource params = scope(companyId, branchId);
        if (status != null) {
            where.append(" AND d.status = :status");
            params.addValue("status", status.name());
        }
        if (type != null) {
            where.append(" AND d.document_type = :documentType");
            params.addValue("documentType", type.name());
        }
        if (search != null && !search.isBlank()) {
            where.append("""
                     AND (
                         LOWER(d.document_number) LIKE :search
                         OR LOWER(COALESCE(d.notes, '')) LIKE :search
                         OR LOWER(COALESCE(d.party_type, '')) LIKE :search
                         OR COALESCE(CAST(d.party_id AS TEXT), '') LIKE :search
                         OR EXISTS (
                             SELECT 1
                             FROM %s search_line
                             JOIN %s search_product ON search_product.product_id = search_line.product_id
                             WHERE search_line.company_id = d.company_id
                               AND search_line.document_id = d.document_id
                               AND (
                                   LOWER(COALESCE(search_product.product_name, '')) LIKE :search
                                   OR LOWER(COALESCE(search_product.name_ar, '')) LIKE :search
                                   OR LOWER(COALESCE(search_product.name_en, '')) LIKE :search
                                   OR LOWER(COALESCE(search_product.sku, '')) LIKE :search
                               )
                         )
                     )
                    """.formatted(
                    TenantSqlIdentifiers.inventoryDocumentLineTable(companyId),
                    TenantSqlIdentifiers.inventoryProductTable(companyId)));
            params.addValue("search", "%" + search.trim().toLowerCase() + "%");
        }
        return new QueryParts(where.toString(), params);
    }

    private String summarySelect(int companyId) {
        return """
                SELECT d.document_id, d.document_number, d.document_type, d.status,
                       d.approval_required, d.company_id, d.branch_id,
                       d.source_branch_id, d.destination_branch_id, d.document_date,
                       d.party_type, d.party_id,
                       CASE WHEN d.party_id IS NULL THEN NULL
                            ELSE d.party_type || ' #' || d.party_id END AS party_name,
                       d.currency_code, d.notes, d.created_by,
                       d.created_at, d.updated_at,
                       d.backorder_of_document_id, d.reversal_of_document_id,
                       (
                           SELECT child.document_id
                           FROM %s child
                           WHERE child.company_id = d.company_id
                             AND child.backorder_of_document_id = d.document_id
                           LIMIT 1
                       ) AS backorder_document_id,
                       (
                           SELECT child.document_id
                           FROM %s child
                           WHERE child.company_id = d.company_id
                             AND child.reversal_of_document_id = d.document_id
                           LIMIT 1
                       ) AS reversal_document_id,
                       d.version,
                       COALESCE(stats.total_lines, 0) AS total_lines,
                       COALESCE(stats.requested_quantity, 0) AS requested_quantity,
                       COALESCE(stats.processed_quantity, 0) AS processed_quantity,
                       COALESCE(stats.remaining_quantity, 0) AS remaining_quantity,
                       COALESCE(stats.total_value, 0) AS total_value
                FROM %s d
                LEFT JOIN LATERAL (
                    SELECT COUNT(*)::integer AS total_lines,
                           COALESCE(SUM(l.requested_quantity), 0) AS requested_quantity,
                           COALESCE(SUM(l.processed_quantity), 0) AS processed_quantity,
                           COALESCE(SUM(l.requested_quantity - l.processed_quantity), 0) AS remaining_quantity,
                           COALESCE(SUM(l.requested_quantity * COALESCE(l.unit_cost, 0)), 0) AS total_value
                    FROM %s l
                    WHERE l.company_id = d.company_id AND l.document_id = d.document_id
                ) stats ON TRUE
                """.formatted(
                TenantSqlIdentifiers.inventoryDocumentTable(companyId),
                TenantSqlIdentifiers.inventoryDocumentTable(companyId),
                TenantSqlIdentifiers.inventoryDocumentTable(companyId),
                TenantSqlIdentifiers.inventoryDocumentLineTable(companyId));
    }

    private InventoryOperationModels.SummaryResponse mapSummary(ResultSet rs, int rowNum) throws SQLException {
        return new InventoryOperationModels.SummaryResponse(
                rs.getLong("document_id"),
                rs.getString("document_number"),
                InventoryDocumentType.valueOf(rs.getString("document_type")),
                InventoryDocumentStatus.valueOf(rs.getString("status")),
                rs.getBoolean("approval_required"),
                rs.getInt("company_id"),
                rs.getInt("branch_id"),
                nullableInteger(rs, "source_branch_id"),
                nullableInteger(rs, "destination_branch_id"),
                rs.getObject("document_date", LocalDate.class),
                rs.getString("party_type"),
                nullableLong(rs, "party_id"),
                rs.getString("party_name"),
                rs.getInt("total_lines"),
                rs.getBigDecimal("requested_quantity"),
                rs.getBigDecimal("processed_quantity"),
                rs.getBigDecimal("remaining_quantity"),
                rs.getString("currency_code"),
                rs.getBigDecimal("total_value"),
                rs.getString("notes"),
                rs.getString("created_by"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                nullableLong(rs, "backorder_of_document_id"),
                nullableLong(rs, "backorder_document_id"),
                nullableLong(rs, "reversal_of_document_id"),
                nullableLong(rs, "reversal_document_id"),
                rs.getLong("version"),
                Set.of());
    }

    private JsonNode json(Object value) {
        if (value == null) {
            return objectMapper.createObjectNode();
        }
        if (value instanceof JsonNode node) {
            return node;
        }
        try {
            return objectMapper.readTree(value.toString());
        } catch (Exception exception) {
            return objectMapper.createObjectNode();
        }
    }

    private MapSqlParameterSource scope(int companyId, int branchId) {
        return new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("branchId", branchId);
    }

    private Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private Integer nullableInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private InventoryDocumentStatus nullableStatus(String value) {
        return value == null ? null : InventoryDocumentStatus.valueOf(value);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String normalized(String value, String fallback) {
        String normalized = blankToNull(value);
        return normalized == null ? fallback : normalized;
    }

    public record CommandRecord(long commandId,
                                Long documentId,
                                String requestHash,
                                String status,
                                JsonNode responsePayload) {
    }

    public record DocumentHeader(long documentId,
                                 InventoryDocumentStatus status,
                                 boolean approvalRequired,
                                 long version) {
    }

    public record PostingHeader(long documentId,
                                String documentNumber,
                                InventoryDocumentType documentType,
                                InventoryDocumentStatus status,
                                boolean approvalRequired,
                                int companyId,
                                int branchId,
                                Integer sourceBranchId,
                                Integer destinationBranchId,
                                LocalDate documentDate,
                                String partyType,
                                Long partyId,
                                String currencyCode,
                                String notes,
                                JsonNode completionSnapshot,
                                Long backorderOfDocumentId,
                                Long reversalOfDocumentId,
                                long version) {
    }

    public record PostingLine(long documentLineId,
                              int lineNumber,
                              long productId,
                              InventoryQuantityDirection direction,
                              BigDecimal requestedQuantity,
                              BigDecimal processedQuantity,
                              String uomCode,
                              BigDecimal unitCost,
                              String reasonCode,
                              Long sourceDocumentLineId,
                              JsonNode metadata,
                              long version) {
    }

    public record ProductLock(long productId,
                              String trackingType,
                              String lifecycleStatus,
                              boolean trackInventory,
                              BigDecimal buyingPrice) {
    }

    public record BranchEligibility(int branchId, long productId, boolean active) {
    }

    public record BalanceLock(int branchId,
                              long productId,
                              BigDecimal quantity,
                              BigDecimal reservedQuantity,
                              long version) {
    }

    private record QueryParts(String where, MapSqlParameterSource params) {
    }
}
