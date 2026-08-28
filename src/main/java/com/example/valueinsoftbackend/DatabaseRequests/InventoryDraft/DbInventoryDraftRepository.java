package com.example.valueinsoftbackend.DatabaseRequests.InventoryDraft;

import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftKind;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.HexFormat;
import java.util.Optional;

@Repository
public class DbInventoryDraftRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public DbInventoryDraftRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public long insertDraft(int companyId,
                            int branchId,
                            String draftNumber,
                            InventoryDraftKind kind,
                            JsonNode payload,
                            String payloadHash,
                            String idempotencyKey,
                            int makerUserId,
                            String makerName) {
        String sql = """
                INSERT INTO %s (
                    company_id, branch_id, draft_number, draft_kind, payload,
                    payload_hash, source_idempotency_key, maker_user_id, maker_name
                ) VALUES (
                    :companyId, :branchId, :draftNumber, :draftKind, CAST(:payload AS jsonb),
                    :payloadHash, :idempotencyKey, :makerUserId, :makerName
                )
                ON CONFLICT (company_id, branch_id, source_idempotency_key) DO NOTHING
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        KeyHolder keys = new GeneratedKeyHolder();
        int rows = jdbc.update(sql, scope(companyId, branchId)
                        .addValue("draftNumber", draftNumber)
                        .addValue("draftKind", kind.name())
                        .addValue("payload", payload.toString())
                        .addValue("payloadHash", payloadHash)
                        .addValue("idempotencyKey", idempotencyKey)
                        .addValue("makerUserId", makerUserId)
                        .addValue("makerName", makerName),
                keys, new String[]{"draft_id"});
        return rows == 1 && keys.getKey() != null ? keys.getKey().longValue() : 0L;
    }

    public Optional<DraftRecord> findBySourceKey(int companyId, int branchId, String idempotencyKey) {
        String sql = selectSql(companyId) + " WHERE d.company_id=:companyId AND d.branch_id=:branchId" +
                " AND d.source_idempotency_key=:idempotencyKey";
        return first(jdbc.query(sql, scope(companyId, branchId)
                .addValue("idempotencyKey", idempotencyKey), this::mapDraft));
    }

    public void storeNormalizedSnapshot(int companyId,
                                        long draftId,
                                        long payloadVersion,
                                        JsonNode payload,
                                        String payloadHash) {
        JsonNode product = payload.has("productDraftSnapshot")
                ? payload.path("productDraftSnapshot")
                : payload.has("catalogRequest")
                    ? payload.path("catalogRequest") : payload.path("receiptRequest").path("product");
        if ((!product.isObject() || product.isEmpty()) && payload.has("existingProductSnapshot")) {
            product = payload.path("existingProductSnapshot");
        }
        if (product.isObject() && !product.isEmpty()) {
            String sql = """
                    INSERT INTO %s (company_id,draft_id,payload_version,product_payload,
                        normalized_name,normalized_sku,normalized_barcode,request_hash)
                    VALUES (:companyId,:draftId,:payloadVersion,CAST(:product AS jsonb),
                        :name,:sku,:barcode,:requestHash)
                    ON CONFLICT (company_id,draft_id,payload_version) DO NOTHING
                    """.formatted(TenantSqlIdentifiers.inventoryDocumentProductDraftTable(companyId));
            jdbc.update(sql, new MapSqlParameterSource().addValue("companyId", companyId)
                    .addValue("draftId", draftId).addValue("payloadVersion", payloadVersion)
                    .addValue("product", product.toString())
                    .addValue("name", normalize(firstText(product, "productName", "nameEn", "nameAr")))
                    .addValue("sku", normalize(firstText(product, "sku")))
                    .addValue("barcode", normalize(firstText(product, "barcode")))
                    .addValue("requestHash", payloadHash));
        }

        JsonNode receipt = payload.path("receiptRequest").path("receipt");
        if (receipt.isObject() && !receipt.isEmpty()) {
            String sql = """
                    INSERT INTO %s (company_id,draft_id,payload_version,acquisition_source,
                        supplier_id,client_id,condition_code,condition_notes,quantity,unit_cost,
                        payment_option,payment_method,paid_amount,reference_number,supporting_references)
                    VALUES (:companyId,:draftId,:payloadVersion,:source,:supplierId,:clientId,
                        :conditionCode,:conditionNotes,:quantity,:unitCost,:paymentOption,
                        :paymentMethod,:paidAmount,:referenceNumber,CAST(:references AS jsonb))
                    ON CONFLICT (company_id,draft_id,payload_version) DO NOTHING
                    """.formatted(TenantSqlIdentifiers.inventoryProductDraftReceiptDetailTable(companyId));
            jdbc.update(sql, new MapSqlParameterSource().addValue("companyId", companyId)
                    .addValue("draftId", draftId).addValue("payloadVersion", payloadVersion)
                    .addValue("source", textOrNull(receipt, "acquisitionSource"))
                    .addValue("supplierId", longOrNull(receipt, "supplierId"))
                    .addValue("clientId", longOrNull(receipt, "clientId"))
                    .addValue("conditionCode", textOrNull(receipt, "conditionCode"))
                    .addValue("conditionNotes", textOrNull(receipt, "conditionNotes"))
                    .addValue("quantity", decimalOrNull(receipt, "quantity"))
                    .addValue("unitCost", decimalOrNull(receipt, "unitCost"))
                    .addValue("paymentOption", textOrNull(receipt, "paymentOption"))
                    .addValue("paymentMethod", textOrNull(receipt, "paymentMethod"))
                    .addValue("paidAmount", decimalOrNull(receipt, "paidAmount"))
                    .addValue("referenceNumber", textOrNull(receipt, "referenceNumber"))
                    .addValue("references", "{}"));
        }

        releaseActiveIdentifiers(companyId, draftId);
        JsonNode units = payload.path("receiptRequest").path("serializedUnits");
        if (units.isArray()) {
            int ordinal = 0;
            for (JsonNode unit : units) {
                String imei = textOrNull(unit, "imei");
                String serial = textOrNull(unit, "serialNumber");
                String type = imei != null ? "IMEI" : serial != null ? "SERIAL" : null;
                String value = imei != null ? imei : serial;
                if (type == null || value == null) continue;
                insertSerial(companyId, draftId, payloadVersion, ++ordinal, type, value, unit);
                insertIdentifier(companyId, draftId, type, value);
            }
        }
        if (product.isObject()) {
            String sku = firstText(product, "sku");
            String barcode = firstText(product, "barcode");
            if (sku != null) insertIdentifier(companyId, draftId, "SKU", sku);
            if (barcode != null) insertIdentifier(companyId, draftId, "BARCODE", barcode);
        }

        JsonNode importItems = payload.path("importItems");
        if (importItems.isArray()) {
            int ordinal = 0;
            for (JsonNode item : importItems) {
                String sql = """
                        INSERT INTO %s (company_id,draft_id,payload_version,item_ordinal,
                            source_row_id,item_snapshot,item_hash)
                        VALUES (:companyId,:draftId,:payloadVersion,:ordinal,:sourceRowId,
                            CAST(:snapshot AS jsonb),:itemHash)
                        ON CONFLICT (company_id,draft_id,payload_version,item_ordinal) DO NOTHING
                        """.formatted(TenantSqlIdentifiers.inventoryProductDraftImportItemTable(companyId));
                jdbc.update(sql, new MapSqlParameterSource().addValue("companyId", companyId)
                        .addValue("draftId", draftId).addValue("payloadVersion", payloadVersion)
                        .addValue("ordinal", ++ordinal).addValue("sourceRowId", longOrNull(item, "rowId"))
                        .addValue("snapshot", item.toString()).addValue("itemHash", hashText(item.toString())));
            }
        }
    }

    public void releaseActiveIdentifiers(int companyId, long draftId) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("companyId", companyId)
                .addValue("draftId", draftId);
        jdbc.update("UPDATE " + TenantSqlIdentifiers.inventoryProductDraftIdentifierTable(companyId) +
                " SET active=FALSE,released_at=NOW() WHERE company_id=:companyId AND draft_id=:draftId AND active", params);
        jdbc.update("UPDATE " + TenantSqlIdentifiers.inventoryProductDraftSerialTable(companyId) +
                " SET active=FALSE,released_at=NOW() WHERE company_id=:companyId AND draft_id=:draftId AND active", params);
    }

    public boolean hasActiveIdentifiers(int companyId, long draftId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM " +
                        TenantSqlIdentifiers.inventoryProductDraftIdentifierTable(companyId) +
                        " WHERE company_id=:companyId AND draft_id=:draftId AND active",
                new MapSqlParameterSource().addValue("companyId", companyId).addValue("draftId", draftId),
                Long.class);
        return count != null && count > 0;
    }

    public Optional<DraftRecord> findById(int companyId, int branchId, long draftId) {
        return findById(companyId, branchId, draftId, false);
    }

    public Optional<DraftRecord> findByIdForUpdate(int companyId, int branchId, long draftId) {
        return findById(companyId, branchId, draftId, true);
    }

    private Optional<DraftRecord> findById(int companyId, int branchId, long draftId, boolean lock) {
        String sql = selectSql(companyId) + " WHERE d.company_id=:companyId AND d.branch_id=:branchId" +
                " AND d.draft_id=:draftId" + (lock ? " FOR UPDATE" : "");
        return first(jdbc.query(sql, scope(companyId, branchId)
                .addValue("draftId", draftId), this::mapDraft));
    }

    public int updatePayload(int companyId,
                             int branchId,
                             long draftId,
                             int makerUserId,
                             long expectedVersion,
                             JsonNode payload,
                             String payloadHash) {
        String sql = """
                UPDATE %s
                   SET payload=CAST(:payload AS jsonb), payload_hash=:payloadHash,
                       updated_at=NOW(), version=version+1
                 WHERE company_id=:companyId AND branch_id=:branchId AND draft_id=:draftId
                   AND maker_user_id=:makerUserId AND status='DRAFT' AND version=:expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId)
                .addValue("draftId", draftId)
                .addValue("makerUserId", makerUserId)
                .addValue("expectedVersion", expectedVersion)
                .addValue("payload", payload.toString())
                .addValue("payloadHash", payloadHash));
    }

    public int submit(int companyId,
                      int branchId,
                      long draftId,
                      int actorUserId,
                      String actorName,
                      long expectedVersion,
                      String workflowMode) {
        String sql = """
                UPDATE %s
                   SET status='PENDING_APPROVAL', workflow_mode=:workflowMode,
                       submitted_by_user_id=:actorUserId, submitted_by_name=:actorName,
                       submitted_at=NOW(), updated_at=NOW(), version=version+1
                 WHERE company_id=:companyId AND branch_id=:branchId AND draft_id=:draftId
                   AND maker_user_id=:actorUserId AND status='DRAFT' AND version=:expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId)
                .addValue("draftId", draftId).addValue("actorUserId", actorUserId)
                .addValue("actorName", actorName).addValue("expectedVersion", expectedVersion)
                .addValue("workflowMode", workflowMode));
    }

    public int withdraw(int companyId, int branchId, long draftId, int actorUserId, long expectedVersion) {
        String sql = """
                UPDATE %s SET status='DRAFT', updated_at=NOW(), version=version+1
                 WHERE company_id=:companyId AND branch_id=:branchId AND draft_id=:draftId
                   AND maker_user_id=:actorUserId AND status='PENDING_APPROVAL'
                   AND version=:expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId).addValue("draftId", draftId)
                .addValue("actorUserId", actorUserId).addValue("expectedVersion", expectedVersion));
    }

    public int reject(int companyId,
                      int branchId,
                      long draftId,
                      int actorUserId,
                      String actorName,
                      String reason,
                      long expectedVersion) {
        String sql = """
                UPDATE %s
                   SET status='REJECTED', rejected_by_user_id=:actorUserId,
                       rejected_by_name=:actorName, rejected_at=NOW(),
                       rejection_reason=:reason, updated_at=NOW(), version=version+1
                 WHERE company_id=:companyId AND branch_id=:branchId AND draft_id=:draftId
                   AND status='PENDING_APPROVAL' AND version=:expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId).addValue("draftId", draftId)
                .addValue("actorUserId", actorUserId).addValue("actorName", actorName)
                .addValue("reason", reason).addValue("expectedVersion", expectedVersion));
    }

    public int cancel(int companyId,
                      int branchId,
                      long draftId,
                      int actorUserId,
                      String actorName,
                      String reason,
                      long expectedVersion,
                      boolean manageAny) {
        String sql = """
                UPDATE %s
                   SET status='CANCELLED', cancelled_by_user_id=:actorUserId,
                       cancelled_by_name=:actorName, cancelled_at=NOW(),
                       cancellation_reason=:reason, updated_at=NOW(), version=version+1
                 WHERE company_id=:companyId AND branch_id=:branchId AND draft_id=:draftId
                   AND status IN ('DRAFT','PENDING_APPROVAL') AND version=:expectedVersion
                   AND (:manageAny OR maker_user_id=:actorUserId)
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId).addValue("draftId", draftId)
                .addValue("actorUserId", actorUserId).addValue("actorName", actorName)
                .addValue("reason", blankToNull(reason)).addValue("expectedVersion", expectedVersion)
                .addValue("manageAny", manageAny));
    }

    public int complete(int companyId,
                        int branchId,
                        long draftId,
                        int actorUserId,
                        String actorName,
                        long expectedVersion,
                        JsonNode snapshot,
                        JsonNode result) {
        String sql = """
                UPDATE %s
                   SET status='COMPLETED', approved_by_user_id=:actorUserId,
                       approved_by_name=:actorName, approved_at=NOW(), completed_at=NOW(),
                       completion_snapshot=CAST(:snapshot AS jsonb),
                       result_payload=CAST(:result AS jsonb), updated_at=NOW(), version=version+1
                 WHERE company_id=:companyId AND branch_id=:branchId AND draft_id=:draftId
                   AND status='PENDING_APPROVAL' AND version=:expectedVersion
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId).addValue("draftId", draftId)
                .addValue("actorUserId", actorUserId).addValue("actorName", actorName)
                .addValue("expectedVersion", expectedVersion)
                .addValue("snapshot", snapshot.toString()).addValue("result", result.toString()));
    }

    public boolean beginCommand(int companyId, int branchId, long draftId, String commandType,
                                String idempotencyKey, String requestHash, int actorUserId) {
        String sql = """
                INSERT INTO %s (company_id,branch_id,draft_id,command_type,idempotency_key,
                    request_hash,actor_user_id)
                VALUES (:companyId,:branchId,:draftId,:commandType,:idempotencyKey,
                    :requestHash,:actorUserId)
                ON CONFLICT (company_id,branch_id,command_type,idempotency_key) DO NOTHING
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftCommandTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId).addValue("draftId", draftId)
                .addValue("commandType", commandType).addValue("idempotencyKey", idempotencyKey)
                .addValue("requestHash", requestHash).addValue("actorUserId", actorUserId)) == 1;
    }

    public Optional<CommandRecord> findCommand(int companyId, int branchId, String commandType,
                                               String idempotencyKey) {
        String sql = """
                SELECT command_id,draft_id,request_hash,status,response_payload,actor_user_id
                  FROM %s
                 WHERE company_id=:companyId AND branch_id=:branchId
                   AND command_type=:commandType AND idempotency_key=:idempotencyKey
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftCommandTable(companyId));
        return first(jdbc.query(sql, scope(companyId, branchId)
                .addValue("commandType", commandType).addValue("idempotencyKey", idempotencyKey),
                (rs, rowNum) -> new CommandRecord(rs.getLong("command_id"),
                        rs.getObject("draft_id", Long.class), rs.getString("request_hash"),
                        rs.getString("status"), json(rs.getObject("response_payload")),
                        rs.getInt("actor_user_id"))));
    }

    public int completeCommand(int companyId, int branchId, String commandType,
                               String idempotencyKey, JsonNode response) {
        String sql = """
                UPDATE %s SET status='COMPLETED', response_payload=CAST(:response AS jsonb),
                       completed_at=NOW()
                 WHERE company_id=:companyId AND branch_id=:branchId
                   AND command_type=:commandType AND idempotency_key=:idempotencyKey
                   AND status='PENDING'
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftCommandTable(companyId));
        return jdbc.update(sql, scope(companyId, branchId).addValue("commandType", commandType)
                .addValue("idempotencyKey", idempotencyKey).addValue("response", response.toString()));
    }

    public List<DraftRecord> list(int companyId,
                                  int branchId,
                                  InventoryDraftStatus status,
                                  InventoryDraftKind kind,
                                  String search,
                                  Integer makerUserId,
                                  boolean approvalHistory,
                                  int page,
                                  int size) {
        QueryParts query = queryParts(companyId, branchId, status, kind, search, makerUserId, approvalHistory);
        String orderBy = approvalHistory
                ? " ORDER BY COALESCE(d.completed_at,d.rejected_at,d.updated_at,d.submitted_at,d.created_at) DESC,d.draft_id DESC"
                : " ORDER BY COALESCE(d.submitted_at,d.created_at) DESC,d.draft_id DESC";
        String sql = selectSql(companyId) + query.where() + orderBy + " LIMIT :size OFFSET :offset";
        query.params().addValue("size", size).addValue("offset", (long) page * size);
        return jdbc.query(sql, query.params(), this::mapDraft);
    }

    public long count(int companyId,
                      int branchId,
                      InventoryDraftStatus status,
                      InventoryDraftKind kind,
                      String search,
                      Integer makerUserId,
                      boolean approvalHistory) {
        QueryParts query = queryParts(companyId, branchId, status, kind, search, makerUserId, approvalHistory);
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM " +
                TenantSqlIdentifiers.inventoryProductDraftTable(companyId) + " d" + query.where(),
                query.params(), Long.class);
        return value == null ? 0 : value;
    }

    public InventoryDraftModels.ApprovalCounts counts(int companyId, int branchId, int eligibleCheckers) {
        String sql = """
                SELECT COUNT(*) AS pending,
                       COUNT(*) FILTER (WHERE submitted_at < NOW() - INTERVAL '24 hours') AS aged,
                       COALESCE(SUM(COALESCE((payload #>> '{receiptRequest,receipt,unitCost}')::numeric,0)
                           * COALESCE((payload #>> '{receiptRequest,receipt,quantity}')::numeric,0)),0) AS total_value,
                       COALESCE(MAX(EXTRACT(EPOCH FROM (NOW()-submitted_at))/3600),0)::integer AS oldest_hours
                  FROM %s
                 WHERE company_id=:companyId AND branch_id=:branchId AND status='PENDING_APPROVAL'
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
        return jdbc.queryForObject(sql, scope(companyId, branchId), (rs, rowNum) ->
                new InventoryDraftModels.ApprovalCounts(rs.getLong("pending"), rs.getLong("aged"),
                        rs.getBigDecimal("total_value"), rs.getInt("oldest_hours"), eligibleCheckers));
    }

    public void insertActivity(int companyId,
                               long draftId,
                               String eventType,
                               InventoryDraftStatus fromStatus,
                               InventoryDraftStatus toStatus,
                               int actorUserId,
                               String actorName,
                               String reason,
                               JsonNode metadata) {
        String sql = """
                INSERT INTO %s (company_id,draft_id,event_type,from_status,to_status,
                    actor_user_id,actor_name,reason,metadata)
                VALUES (:companyId,:draftId,:eventType,:fromStatus,:toStatus,
                    :actorUserId,:actorName,:reason,CAST(:metadata AS jsonb))
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftActivityTable(companyId));
        jdbc.update(sql, new MapSqlParameterSource().addValue("companyId", companyId)
                .addValue("draftId", draftId).addValue("eventType", eventType)
                .addValue("fromStatus", fromStatus == null ? null : fromStatus.name())
                .addValue("toStatus", toStatus == null ? null : toStatus.name())
                .addValue("actorUserId", actorUserId).addValue("actorName", actorName)
                .addValue("reason", blankToNull(reason))
                .addValue("metadata", metadata == null ? "{}" : metadata.toString()));
    }

    public List<InventoryDraftModels.ActivityResponse> activity(int companyId, long draftId) {
        String sql = """
                SELECT activity_id,event_type,from_status,to_status,actor_user_id,
                       actor_name,reason,metadata,created_at
                  FROM %s WHERE company_id=:companyId AND draft_id=:draftId
                 ORDER BY created_at,activity_id
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftActivityTable(companyId));
        return jdbc.query(sql, new MapSqlParameterSource().addValue("companyId", companyId)
                .addValue("draftId", draftId), (rs, rowNum) -> new InventoryDraftModels.ActivityResponse(
                rs.getLong("activity_id"), rs.getString("event_type"),
                nullableStatus(rs.getString("from_status")), nullableStatus(rs.getString("to_status")),
                rs.getInt("actor_user_id"), rs.getString("actor_name"), rs.getString("reason"),
                responseValue(rs.getObject("metadata")), rs.getObject("created_at", OffsetDateTime.class)));
    }

    public PolicyRecord policy(int companyId, int branchId) {
        String sql = """
                SELECT COALESCE(v.value_json #>> '{}', d.default_value_json #>> '{}', 'MAKER_CHECKER') AS mode,
                       COALESCE(v.version,0) AS version
                  FROM public.branch_setting_definitions d
                  LEFT JOIN public.branch_setting_values v
                    ON v.setting_key=d.setting_key AND v.tenant_id=:companyId
                   AND v.branch_id=:branchId AND v.active
                 WHERE d.setting_key='inventory.receiptWorkflowMode'
                """;
        return jdbc.queryForObject(sql, scope(companyId, branchId),
                (rs, rowNum) -> new PolicyRecord(rs.getString("mode"), rs.getLong("version")));
    }

    public int updatePolicy(int companyId,
                            int branchId,
                            String mode,
                            long expectedVersion,
                            int actorUserId,
                            String actorName) {
        if (expectedVersion == 0) {
            String insert = """
                    INSERT INTO public.branch_setting_values
                        (tenant_id,branch_id,setting_key,value_json,active,created_by,updated_by,version)
                    VALUES (:companyId,:branchId,'inventory.receiptWorkflowMode',
                        to_jsonb(CAST(:mode AS text)),TRUE,:actorName,:actorName,1)
                    ON CONFLICT (branch_id,setting_key) DO NOTHING
                    """;
            int inserted = jdbc.update(insert, scope(companyId, branchId)
                    .addValue("mode", mode).addValue("actorName", actorName));
            if (inserted == 1) return 1;
        }
        String update = """
                UPDATE public.branch_setting_values
                   SET value_json=to_jsonb(CAST(:mode AS text)), updated_by=:actorName,
                       updated_at=NOW(), version=version+1
                 WHERE tenant_id=:companyId AND branch_id=:branchId
                   AND setting_key='inventory.receiptWorkflowMode' AND version=:expectedVersion
                """;
        return jdbc.update(update, scope(companyId, branchId).addValue("mode", mode)
                .addValue("actorName", actorName).addValue("expectedVersion", expectedVersion));
    }

    public void insertPolicyAudit(int companyId,
                                  int branchId,
                                  String oldMode,
                                  String newMode,
                                  long previousVersion,
                                  int actorUserId,
                                  String actorName,
                                  String reason) {
        String sql = """
                INSERT INTO public.inventory_draft_policy_audit
                    (company_id,branch_id,old_value_json,new_value_json,previous_version,new_version,
                     actor_user_id,actor_name,reason)
                VALUES (:companyId,:branchId,to_jsonb(CAST(:oldMode AS text)),to_jsonb(CAST(:newMode AS text)),
                    :previousVersion,:newVersion,:actorUserId,:actorName,:reason)
                """;
        jdbc.update(sql, scope(companyId, branchId).addValue("oldMode", oldMode)
                .addValue("newMode", newMode).addValue("previousVersion", previousVersion)
                .addValue("newVersion", previousVersion + 1).addValue("actorUserId", actorUserId)
                .addValue("actorName", actorName).addValue("reason", reason));
    }

    private QueryParts queryParts(int companyId,
                                  int branchId,
                                  InventoryDraftStatus status,
                                  InventoryDraftKind kind,
                                  String search,
                                  Integer makerUserId,
                                  boolean approvalHistory) {
        StringBuilder where = new StringBuilder(" WHERE d.company_id=:companyId AND d.branch_id=:branchId");
        MapSqlParameterSource params = scope(companyId, branchId);
        if (approvalHistory) {
            where.append(" AND d.status IN ('APPROVED','IN_PROGRESS','COMPLETED','REJECTED','CANCELLED')");
        }
        if (status != null) { where.append(" AND d.status=:status"); params.addValue("status", status.name()); }
        if (kind != null) { where.append(" AND d.draft_kind=:kind"); params.addValue("kind", kind.name()); }
        if (makerUserId != null) { where.append(" AND d.maker_user_id=:makerUserId"); params.addValue("makerUserId", makerUserId); }
        if (search != null && !search.isBlank()) {
            where.append(" AND (LOWER(d.draft_number) LIKE :search OR LOWER(d.payload::text) LIKE :search)");
            params.addValue("search", "%" + search.trim().toLowerCase() + "%");
        }
        return new QueryParts(where.toString(), params);
    }

    private String selectSql(int companyId) {
        return """
                SELECT d.draft_id,d.draft_number,d.draft_kind,d.status,d.company_id,d.branch_id,
                       d.payload_schema_version,d.payload,d.payload_hash,d.workflow_mode,
                       d.source_idempotency_key,d.maker_user_id,d.maker_name,
                       d.submitted_by_user_id,d.submitted_by_name,d.submitted_at,
                       d.approved_by_user_id,d.approved_by_name,d.approved_at,
                       d.rejected_by_user_id,d.rejected_by_name,d.rejected_at,d.rejection_reason,
                       d.completed_at,d.completion_snapshot,d.result_payload,
                       d.created_at,d.updated_at,d.version
                  FROM %s d
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftTable(companyId));
    }

    private DraftRecord mapDraft(ResultSet rs, int rowNum) throws SQLException {
        return new DraftRecord(rs.getLong("draft_id"), rs.getString("draft_number"),
                InventoryDraftKind.valueOf(rs.getString("draft_kind")),
                InventoryDraftStatus.valueOf(rs.getString("status")), rs.getInt("company_id"),
                rs.getInt("branch_id"), rs.getInt("payload_schema_version"), json(rs.getObject("payload")),
                rs.getString("payload_hash"), rs.getString("workflow_mode"),
                rs.getString("source_idempotency_key"), rs.getInt("maker_user_id"), rs.getString("maker_name"),
                nullableInteger(rs, "submitted_by_user_id"), rs.getString("submitted_by_name"),
                rs.getObject("submitted_at", OffsetDateTime.class), nullableInteger(rs, "approved_by_user_id"),
                rs.getString("approved_by_name"), rs.getObject("approved_at", OffsetDateTime.class),
                nullableInteger(rs, "rejected_by_user_id"), rs.getString("rejected_by_name"),
                rs.getObject("rejected_at", OffsetDateTime.class), rs.getString("rejection_reason"),
                rs.getObject("completed_at", OffsetDateTime.class), jsonNullable(rs.getObject("completion_snapshot")),
                jsonNullable(rs.getObject("result_payload")), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class), rs.getLong("version"));
    }

    private JsonNode json(Object value) {
        try { return value instanceof JsonNode node ? node : objectMapper.readTree(String.valueOf(value)); }
        catch (Exception exception) { return objectMapper.createObjectNode(); }
    }

    private Object responseValue(Object value) {
        return value == null ? null : objectMapper.convertValue(json(value), Object.class);
    }

    private void insertIdentifier(int companyId, long draftId, String type, String value) {
        String normalized = normalize(value);
        if (normalized == null) return;
        String sql = "INSERT INTO " + TenantSqlIdentifiers.inventoryProductDraftIdentifierTable(companyId) +
                " (company_id,draft_id,identifier_type,normalized_value)" +
                " VALUES (:companyId,:draftId,:type,:normalized)";
        jdbc.update(sql, new MapSqlParameterSource().addValue("companyId", companyId)
                .addValue("draftId", draftId).addValue("type", type)
                .addValue("normalized", normalized));
    }

    private void insertSerial(int companyId, long draftId, long version, int ordinal,
                              String type, String value, JsonNode metadata) {
        String sql = """
                INSERT INTO %s (company_id,draft_id,payload_version,line_number,identifier_type,
                    identifier_value,normalized_identifier,condition_code,metadata)
                VALUES (:companyId,:draftId,:version,:ordinal,:type,:value,:normalized,
                    :conditionCode,CAST(:metadata AS jsonb))
                """.formatted(TenantSqlIdentifiers.inventoryProductDraftSerialTable(companyId));
        jdbc.update(sql, new MapSqlParameterSource().addValue("companyId", companyId)
                .addValue("draftId", draftId).addValue("version", version)
                .addValue("ordinal", ordinal).addValue("type", type).addValue("value", value.trim())
                .addValue("normalized", normalize(value))
                .addValue("conditionCode", textOrNull(metadata, "conditionCode"))
                .addValue("metadata", metadata.toString()));
    }

    private String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = textOrNull(node, field);
            if (value != null) return value;
        }
        return null;
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? null : value.asText().trim();
    }

    private Long longOrNull(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || !value.canConvertToLong() || value.asLong() <= 0
                ? null : value.asLong();
    }

    private BigDecimal decimalOrNull(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || !value.isNumber() ? null : value.decimalValue();
    }

    private String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private String hashText(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private JsonNode jsonNullable(Object value) { return value == null ? null : json(value); }
    private Integer nullableInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column); return rs.wasNull() ? null : value;
    }
    private InventoryDraftStatus nullableStatus(String value) {
        return value == null ? null : InventoryDraftStatus.valueOf(value);
    }
    private MapSqlParameterSource scope(int companyId, int branchId) {
        return new MapSqlParameterSource().addValue("companyId", companyId).addValue("branchId", branchId);
    }
    private <T> Optional<T> first(List<T> values) { return values.isEmpty() ? Optional.empty() : Optional.of(values.get(0)); }
    private String blankToNull(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    public record DraftRecord(long draftId, String draftNumber, InventoryDraftKind draftKind,
                              InventoryDraftStatus status, int companyId, int branchId,
                              int payloadSchemaVersion, JsonNode payload, String payloadHash,
                              String workflowMode, String sourceIdempotencyKey, int makerUserId,
                              String makerName, Integer submittedByUserId, String submittedByName,
                              OffsetDateTime submittedAt, Integer approvedByUserId, String approvedByName,
                              OffsetDateTime approvedAt, Integer rejectedByUserId, String rejectedByName,
                              OffsetDateTime rejectedAt, String rejectionReason, OffsetDateTime completedAt,
                              JsonNode completionSnapshot, JsonNode resultPayload, OffsetDateTime createdAt,
                              OffsetDateTime updatedAt, long version) {
    }
    public record PolicyRecord(String workflowMode, long version) { }
    public record CommandRecord(long commandId, Long draftId, String requestHash, String status,
                                JsonNode responsePayload, int actorUserId) { }
    private record QueryParts(String where, MapSqlParameterSource params) { }
}
