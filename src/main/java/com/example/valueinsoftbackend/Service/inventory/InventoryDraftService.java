package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbInventoryProductReceiptRepository;
import com.example.valueinsoftbackend.DatabaseRequests.InventoryDraft.DbInventoryDraftRepository;
import com.example.valueinsoftbackend.DatabaseRequests.InventoryImport.ProductImportRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftKind;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogProductSaveRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptOperationMode;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptRequest;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.Service.product.ProductImportConfirmService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.Year;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class InventoryDraftService {
    public static final String MAKER_CHECKER = "MAKER_CHECKER";
    public static final String DIRECT_POST = "DIRECT_POST";
    private static final int MAX_PAGE_OFFSET = 1_000_000;

    private final DbInventoryDraftRepository repository;
    private final DbUsers dbUsers;
    private final AuthorizationService authorizationService;
    private final InventoryProductReceiptService receiptService;
    private final InventoryCatalogService catalogService;
    private final ProductImportConfirmService importConfirmService;
    private final ProductImportRepository importRepository;
    private final DbInventoryProductReceiptRepository receiptRepository;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalObjectMapper;

    public InventoryDraftService(DbInventoryDraftRepository repository,
                                 DbUsers dbUsers,
                                 AuthorizationService authorizationService,
                                 InventoryProductReceiptService receiptService,
                                 InventoryCatalogService catalogService,
                                 ProductImportConfirmService importConfirmService,
                                 ProductImportRepository importRepository,
                                 DbInventoryProductReceiptRepository receiptRepository,
                                 ObjectMapper objectMapper) {
        this.repository = repository;
        this.dbUsers = dbUsers;
        this.authorizationService = authorizationService;
        this.receiptService = receiptService;
        this.catalogService = catalogService;
        this.importConfirmService = importConfirmService;
        this.importRepository = importRepository;
        this.receiptRepository = receiptRepository;
        this.objectMapper = objectMapper;
        this.canonicalObjectMapper = objectMapper.copy()
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    @Transactional
    public InventoryDraftModels.DraftResponse create(String principalName,
                                                      InventoryDraftModels.CreateRequest request) {
        validateScope(request.companyId(), request.branchId());
        ObjectNode clientPayload = clientPayload(request.payload());
        validatePayload(request.draftKind(), clientPayload, request.companyId(), request.branchId());
        Actor actor = actor(principalName);
        String key = requiredKey(request.idempotencyKey());
        String payloadHash = hash(clientPayload);
        DbInventoryDraftRepository.DraftRecord existing = repository.findBySourceKey(
                        request.companyId(), request.branchId(), key)
                .orElse(null);
        if (existing != null) {
            requireSameCreate(existing, request.draftKind(), payloadHash);
            return present(existing, actor);
        }
        ObjectNode preparedPayload = prepareDraftPayload(request.draftKind(), clientPayload,
                request.companyId(), request.branchId());

        String draftNumber = draftNumber(request.draftKind());
        long draftId = repository.insertDraft(request.companyId(), request.branchId(), draftNumber,
                request.draftKind(), preparedPayload, payloadHash, key, actor.userId(), actor.name());
        DbInventoryDraftRepository.DraftRecord created = draftId > 0
                ? requireDraft(request.companyId(), request.branchId(), draftId)
                : repository.findBySourceKey(request.companyId(), request.branchId(), key)
                    .orElseThrow(() -> internal("INVENTORY_DRAFT_CREATE_CONFLICT",
                            "Inventory draft could not be created exactly once"));
        requireSameCreate(created, request.draftKind(), payloadHash);
        if (draftId > 0) {
            storeSnapshot(created, preparedPayload, payloadHash, 0L);
            repository.insertActivity(request.companyId(), draftId, "CREATED", null,
                    InventoryDraftStatus.DRAFT, actor.userId(), actor.name(), null,
                    objectMapper.valueToTree(Map.of("draftKind", request.draftKind().name())));
        }
        return present(created, actor);
    }

    @Transactional
    public InventoryDraftModels.DraftResponse createReceiptDraft(String principalName,
                                                                  ProductReceiptRequest receiptRequest) {
        InventoryDraftKind kind = receiptRequest.getOperationMode() == ProductReceiptOperationMode.CREATE_PRODUCT_AND_RECEIVE
                ? InventoryDraftKind.PRODUCT_RECEIPT_NEW
                : InventoryDraftKind.PRODUCT_RECEIPT_EXISTING;
        ObjectNode payload = objectMapper.createObjectNode();
        payload.set("receiptRequest", objectMapper.valueToTree(receiptRequest));
        return create(principalName, new InventoryDraftModels.CreateRequest(
                receiptRequest.getCompanyId(), receiptRequest.getBranchId(), kind,
                payload, receiptRequest.getIdempotencyKey()));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse createAndSubmitReceipt(String principalName,
                                                                      ProductReceiptRequest request) {
        InventoryDraftModels.DraftResponse created = createReceiptDraft(principalName, request);
        if (created.status() != InventoryDraftStatus.DRAFT) return created;
        return submit(principalName, created.companyId(), created.branchId(), created.draftId(),
                new InventoryDraftModels.CommandRequest(created.version(),
                        requiredKey(request.getIdempotencyKey()) + ":submit", null));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse createAndSubmitCatalog(String principalName,
                                                                      InventoryCatalogProductSaveRequest request,
                                                                      String idempotencyKey) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.set("catalogRequest", objectMapper.valueToTree(request));
        InventoryDraftModels.DraftResponse created = create(principalName,
                new InventoryDraftModels.CreateRequest(request.getCompanyId(), request.getBranchId(),
                        InventoryDraftKind.CATALOG_PRODUCT, payload, requiredKey(idempotencyKey)));
        if (created.status() != InventoryDraftStatus.DRAFT) return created;
        return submit(principalName, created.companyId(), created.branchId(), created.draftId(),
                new InventoryDraftModels.CommandRequest(created.version(),
                        requiredKey(idempotencyKey) + ":submit", null));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse createAndSubmitImport(String principalName,
                                                                     int companyId,
                                                                     int branchId,
                                                                     long batchId,
                                                                     ProductImportConfirmRequest request,
                                                                     String idempotencyKey) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("importBatchId", batchId);
        payload.set("confirmRequest", objectMapper.valueToTree(
                request == null ? new ProductImportConfirmRequest() : request));
        ProductImportRepository.EligibleRowsSnapshot importSnapshot =
                importRepository.eligibleRowsSnapshot(companyId, batchId);
        payload.put("importItemsFingerprint", importSnapshot.fingerprint());
        payload.put("importItemCount", importSnapshot.count());
        InventoryDraftModels.DraftResponse created = create(principalName,
                new InventoryDraftModels.CreateRequest(companyId, branchId,
                        InventoryDraftKind.PRODUCT_IMPORT, payload, requiredKey(idempotencyKey)));
        if (created.status() != InventoryDraftStatus.DRAFT) return created;
        return submit(principalName, companyId, branchId, created.draftId(),
                new InventoryDraftModels.CommandRequest(created.version(),
                        requiredKey(idempotencyKey) + ":submit", null));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse update(String principalName,
                                                      int companyId,
                                                      int branchId,
                                                      long draftId,
                                                      InventoryDraftModels.UpdateRequest request) {
        validateScope(companyId, branchId);
        Actor actor = actor(principalName);
        DbInventoryDraftRepository.DraftRecord current = requireDraft(companyId, branchId, draftId);
        requireMaker(current, actor);
        if (!beginCommand(current, "EDIT", request.idempotencyKey(), request, actor)) {
            return replayCommand(current, "EDIT", request.idempotencyKey(), actor);
        }
        ObjectNode clientPayload = clientPayload(request.payload());
        validatePayload(current.draftKind(), clientPayload, companyId, branchId);
        ObjectNode preparedPayload = prepareDraftPayload(current.draftKind(), clientPayload, companyId, branchId);
        String payloadHash = hash(clientPayload);
        if (repository.updatePayload(companyId, branchId, draftId, actor.userId(),
                request.expectedVersion(), preparedPayload, payloadHash) != 1) {
            throw versionConflict();
        }
        storeSnapshot(current, preparedPayload, payloadHash, request.expectedVersion() + 1);
        repository.insertActivity(companyId, draftId, "EDITED", InventoryDraftStatus.DRAFT,
                InventoryDraftStatus.DRAFT, actor.userId(), actor.name(), null,
                objectMapper.valueToTree(Map.of("expectedVersion", request.expectedVersion())));
        return finishCommand(companyId, branchId, "EDIT", request.idempotencyKey(),
                present(requireDraft(companyId, branchId, draftId), actor));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse submit(String principalName,
                                                      int companyId,
                                                      int branchId,
                                                      long draftId,
                                                      InventoryDraftModels.CommandRequest request) {
        validateScope(companyId, branchId);
        Actor actor = actor(principalName);
        DbInventoryDraftRepository.DraftRecord current = repository.findByIdForUpdate(companyId, branchId, draftId)
                .orElseThrow(this::notFound);
        requireMaker(current, actor);
        if (!beginCommand(current, "SUBMIT", request.idempotencyKey(), request, actor)) {
            return replayCommand(current, "SUBMIT", request.idempotencyKey(), actor);
        }
        if (!repository.hasActiveIdentifiers(companyId, draftId)) {
            storeSnapshot(current, current.payload(), current.payloadHash(), current.version());
        }
        validatePayload(current.draftKind(), current.payload(), companyId, branchId);
        DbInventoryDraftRepository.PolicyRecord policy = repository.policy(companyId, branchId);
        String mode = normalizeMode(policy.workflowMode());
        if (MAKER_CHECKER.equals(mode) && eligibleCheckerCount(companyId, branchId, actor.userId()) < 1) {
            throw conflict("INVENTORY_DRAFT_NO_ELIGIBLE_CHECKER",
                    "This branch has no distinct eligible inventory draft checker");
        }
        if (repository.submit(companyId, branchId, draftId, actor.userId(), actor.name(),
                request.expectedVersion(), mode) != 1) {
            throw versionConflict();
        }
        repository.insertActivity(companyId, draftId, "SUBMITTED", InventoryDraftStatus.DRAFT,
                InventoryDraftStatus.PENDING_APPROVAL, actor.userId(), actor.name(), request.reason(),
                objectMapper.valueToTree(Map.of("workflowMode", mode, "policyVersion", policy.version())));
        DbInventoryDraftRepository.DraftRecord submitted = requireDraft(companyId, branchId, draftId);
        if (DIRECT_POST.equals(mode)) {
            return finishCommand(companyId, branchId, "SUBMIT", request.idempotencyKey(),
                    post(submitted, actor, false));
        }
        return finishCommand(companyId, branchId, "SUBMIT", request.idempotencyKey(),
                present(submitted, actor));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse withdraw(String principalName,
                                                        int companyId,
                                                        int branchId,
                                                        long draftId,
                                                        InventoryDraftModels.CommandRequest request) {
        Actor actor = actor(principalName);
        DbInventoryDraftRepository.DraftRecord current = requireDraft(companyId, branchId, draftId);
        requireMaker(current, actor);
        if (!beginCommand(current, "WITHDRAW", request.idempotencyKey(), request, actor)) {
            return replayCommand(current, "WITHDRAW", request.idempotencyKey(), actor);
        }
        if (repository.withdraw(companyId, branchId, draftId, actor.userId(), request.expectedVersion()) != 1) {
            throw versionConflict();
        }
        repository.insertActivity(companyId, draftId, "WITHDRAWN",
                InventoryDraftStatus.PENDING_APPROVAL, InventoryDraftStatus.DRAFT,
                actor.userId(), actor.name(), request.reason(), objectMapper.createObjectNode());
        repository.releaseActiveIdentifiers(companyId, draftId);
        return finishCommand(companyId, branchId, "WITHDRAW", request.idempotencyKey(),
                present(requireDraft(companyId, branchId, draftId), actor));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse approve(String principalName,
                                                       int companyId,
                                                       int branchId,
                                                       long draftId,
                                                       InventoryDraftModels.CommandRequest request) {
        Actor actor = actor(principalName);
        DbInventoryDraftRepository.DraftRecord current = repository.findByIdForUpdate(companyId, branchId, draftId)
                .orElseThrow(this::notFound);
        if (current.makerUserId() == actor.userId()) {
            throw conflict("INVENTORY_DRAFT_MAKER_CHECKER_REQUIRED",
                    "The maker cannot approve their own inventory draft");
        }
        requireApprovalCapabilities(actor, companyId, branchId);
        if (!beginCommand(current, "APPROVE", request.idempotencyKey(), request, actor)) {
            return replayCommand(current, "APPROVE", request.idempotencyKey(), actor);
        }
        if (current.version() != request.expectedVersion()) throw versionConflict();
        if (current.status() != InventoryDraftStatus.PENDING_APPROVAL) {
            throw statusConflict("approve", current.status());
        }
        validatePayload(current.draftKind(), current.payload(), companyId, branchId);
        return finishCommand(companyId, branchId, "APPROVE", request.idempotencyKey(),
                post(current, actor, true));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse reject(String principalName,
                                                      int companyId,
                                                      int branchId,
                                                      long draftId,
                                                      InventoryDraftModels.RejectRequest request) {
        Actor actor = actor(principalName);
        requireApprovalCapabilities(actor, companyId, branchId);
        DbInventoryDraftRepository.DraftRecord current = repository.findByIdForUpdate(companyId, branchId, draftId)
                .orElseThrow(this::notFound);
        if (current.makerUserId() == actor.userId()) {
            throw conflict("INVENTORY_DRAFT_MAKER_CHECKER_REQUIRED",
                    "The maker cannot reject their own inventory draft as checker");
        }
        if (!beginCommand(current, "REJECT", request.idempotencyKey(), request, actor)) {
            return replayCommand(current, "REJECT", request.idempotencyKey(), actor);
        }
        String reason = requiredReason(request.reason());
        if (repository.reject(companyId, branchId, draftId, actor.userId(), actor.name(), reason,
                request.expectedVersion()) != 1) {
            throw versionConflict();
        }
        repository.insertActivity(companyId, draftId, "REJECTED",
                InventoryDraftStatus.PENDING_APPROVAL, InventoryDraftStatus.REJECTED,
                actor.userId(), actor.name(), reason, objectMapper.createObjectNode());
        repository.releaseActiveIdentifiers(companyId, draftId);
        return finishCommand(companyId, branchId, "REJECT", request.idempotencyKey(),
                present(requireDraft(companyId, branchId, draftId), actor));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse cancel(String principalName,
                                                      int companyId,
                                                      int branchId,
                                                      long draftId,
                                                      InventoryDraftModels.CommandRequest request) {
        Actor actor = actor(principalName);
        DbInventoryDraftRepository.DraftRecord current = requireDraft(companyId, branchId, draftId);
        boolean manageAny = authorizationService.hasAuthenticatedCapability(
                actor.name(), companyId, branchId, "inventory.draft.approve");
        if (!manageAny) requireMaker(current, actor);
        if (!beginCommand(current, "CANCEL", request.idempotencyKey(), request, actor)) {
            return replayCommand(current, "CANCEL", request.idempotencyKey(), actor);
        }
        if (repository.cancel(companyId, branchId, draftId, actor.userId(), actor.name(),
                request.reason(), request.expectedVersion(), manageAny) != 1) {
            throw versionConflict();
        }
        repository.insertActivity(companyId, draftId, "CANCELLED", current.status(),
                InventoryDraftStatus.CANCELLED, actor.userId(), actor.name(), request.reason(),
                objectMapper.createObjectNode());
        repository.releaseActiveIdentifiers(companyId, draftId);
        return finishCommand(companyId, branchId, "CANCEL", request.idempotencyKey(),
                present(requireDraft(companyId, branchId, draftId), actor));
    }

    @Transactional
    public InventoryDraftModels.DraftResponse cloneDraft(String principalName,
                                                          int companyId,
                                                          int branchId,
                                                          long draftId,
                                                          InventoryDraftModels.CommandRequest request) {
        Actor actor = actor(principalName);
        DbInventoryDraftRepository.DraftRecord source = requireDraft(companyId, branchId, draftId);
        if (!Set.of(InventoryDraftStatus.REJECTED, InventoryDraftStatus.CANCELLED,
                InventoryDraftStatus.COMPLETED).contains(source.status())) {
            throw statusConflict("clone", source.status());
        }
        if (!beginCommand(source, "CLONE", request.idempotencyKey(), request, actor)) {
            return replayCommand(source, "CLONE", request.idempotencyKey(), actor);
        }
        InventoryDraftModels.DraftResponse cloned = create(principalName,
                new InventoryDraftModels.CreateRequest(companyId, branchId, source.draftKind(),
                        source.payload(), request.idempotencyKey()));
        repository.insertActivity(companyId, cloned.draftId(), "CLONED", null,
                InventoryDraftStatus.DRAFT, actor.userId(), actor.name(), request.reason(),
                objectMapper.valueToTree(Map.of("clonedFromDraftId", draftId)));
        return finishCommand(companyId, branchId, "CLONE", request.idempotencyKey(),
                detail(principalName, companyId, branchId, cloned.draftId()));
    }

    @Transactional(readOnly = true)
    public InventoryDraftModels.DraftResponse detail(String principalName,
                                                      int companyId,
                                                      int branchId,
                                                      long draftId) {
        Actor actor = actor(principalName);
        return present(requireDraft(companyId, branchId, draftId), actor);
    }

    @Transactional(readOnly = true)
    public List<InventoryDraftModels.ActivityResponse> activity(String principalName,
                                                                 int companyId,
                                                                 int branchId,
                                                                 long draftId) {
        actor(principalName);
        requireDraft(companyId, branchId, draftId);
        return repository.activity(companyId, draftId);
    }

    @Transactional(readOnly = true)
    public InventoryDraftModels.PageResponse list(String principalName,
                                                   int companyId,
                                                   int branchId,
                                                   InventoryDraftStatus status,
                                                   InventoryDraftKind kind,
                                                   String search,
                                                   int page,
                                                   int size,
                                                   boolean approvals,
                                                   boolean approvalHistory) {
        Actor actor = actor(principalName);
        int safeSize = Math.max(1, Math.min(size, 200));
        int safePage = Math.min(Math.max(0, page), MAX_PAGE_OFFSET / safeSize);
        InventoryDraftStatus effectiveStatus = approvals && !approvalHistory
                ? InventoryDraftStatus.PENDING_APPROVAL
                : status;
        Integer maker = approvals ? null : actor.userId();
        List<InventoryDraftModels.DraftSummary> items = repository.list(companyId, branchId,
                        effectiveStatus, kind, search, maker, approvalHistory, safePage, safeSize).stream()
                .map(record -> summary(record, actor)).toList();
        long total = repository.count(companyId, branchId, effectiveStatus, kind, search, maker, approvalHistory);
        return new InventoryDraftModels.PageResponse(items, safePage, safeSize, total,
                total == 0 ? 0 : (int) Math.ceil((double) total / safeSize));
    }

    @Transactional(readOnly = true)
    public InventoryDraftModels.ApprovalCounts approvalCounts(String principalName,
                                                               int companyId,
                                                               int branchId) {
        Actor actor = actor(principalName);
        requireApprovalCapabilities(actor, companyId, branchId);
        return repository.counts(companyId, branchId,
                eligibleCheckerCount(companyId, branchId, -1));
    }

    @Transactional(readOnly = true)
    public InventoryDraftModels.PolicyResponse policy(String principalName, int companyId, int branchId) {
        actor(principalName);
        DbInventoryDraftRepository.PolicyRecord policy = repository.policy(companyId, branchId);
        return new InventoryDraftModels.PolicyResponse(companyId, branchId,
                normalizeMode(policy.workflowMode()), policy.version(),
                eligibleCheckerCount(companyId, branchId, -1));
    }

    @Transactional
    public InventoryDraftModels.PolicyResponse updatePolicy(String principalName,
                                                             int companyId,
                                                             int branchId,
                                                             InventoryDraftModels.PolicyUpdateRequest request) {
        Actor actor = actor(principalName);
        authorizationService.assertAuthenticatedCapability(actor.name(), companyId, branchId,
                "inventory.draft.policy.manage");
        String mode = normalizeMode(request.workflowMode());
        String reason = requiredReason(request.reason());
        DbInventoryDraftRepository.PolicyRecord before = repository.policy(companyId, branchId);
        if (before.version() != request.expectedVersion()) throw versionConflict();
        if (before.workflowMode().equalsIgnoreCase(mode)) {
            return new InventoryDraftModels.PolicyResponse(companyId, branchId, mode,
                    before.version(), eligibleCheckerCount(companyId, branchId, -1));
        }
        if (repository.updatePolicy(companyId, branchId, mode, request.expectedVersion(),
                actor.userId(), actor.name()) != 1) {
            throw versionConflict();
        }
        repository.insertPolicyAudit(companyId, branchId, normalizeMode(before.workflowMode()), mode,
                before.version(), actor.userId(), actor.name(), reason);
        return policy(principalName, companyId, branchId);
    }

    private boolean beginCommand(DbInventoryDraftRepository.DraftRecord draft,
                                 String commandType,
                                 String idempotencyKey,
                                 Object request,
                                 Actor actor) {
        String key = requiredKey(idempotencyKey);
        ObjectNode envelope = objectMapper.createObjectNode();
        envelope.put("draftId", draft.draftId());
        envelope.set("request", objectMapper.valueToTree(request));
        String requestHash = hash(envelope);
        if (repository.beginCommand(draft.companyId(), draft.branchId(), draft.draftId(), commandType,
                key, requestHash, actor.userId())) {
            return true;
        }
        DbInventoryDraftRepository.CommandRecord command = repository.findCommand(
                        draft.companyId(), draft.branchId(), commandType, key)
                .orElseThrow(() -> conflict("INVENTORY_DRAFT_COMMAND_CONFLICT",
                        "The inventory draft command could not be reserved"));
        if (command.draftId() == null || command.draftId() != draft.draftId()
                || command.actorUserId() != actor.userId()
                || !requestHash.equals(command.requestHash())) {
            throw conflict("INVENTORY_DRAFT_IDEMPOTENCY_CONFLICT",
                    "The idempotency key was already used for a different inventory draft command");
        }
        if (!"COMPLETED".equals(command.status())) {
            throw conflict("INVENTORY_DRAFT_COMMAND_IN_PROGRESS",
                    "The inventory draft command is still in progress; retry safely with the same key");
        }
        return false;
    }

    private InventoryDraftModels.DraftResponse finishCommand(int companyId,
                                                              int branchId,
                                                              String commandType,
                                                              String idempotencyKey,
                                                              InventoryDraftModels.DraftResponse response) {
        if (repository.completeCommand(companyId, branchId, commandType, requiredKey(idempotencyKey),
                objectMapper.valueToTree(response)) != 1) {
            throw internal("INVENTORY_DRAFT_COMMAND_COMPLETE_FAILED",
                    "The inventory draft command result could not be frozen");
        }
        return response;
    }

    private InventoryDraftModels.DraftResponse replayCommand(DbInventoryDraftRepository.DraftRecord draft,
                                                              String commandType,
                                                              String idempotencyKey,
                                                              Actor actor) {
        DbInventoryDraftRepository.CommandRecord command = repository.findCommand(
                        draft.companyId(), draft.branchId(), commandType, requiredKey(idempotencyKey))
                .orElseThrow(() -> internal("INVENTORY_DRAFT_COMMAND_REPLAY_MISSING",
                        "The completed inventory draft command result is unavailable"));
        JsonNode response = command.responsePayload();
        if (response == null || !response.isObject()) {
            return present(requireDraft(draft.companyId(), draft.branchId(), draft.draftId()), actor);
        }
        return tree(response, InventoryDraftModels.DraftResponse.class,
                "INVENTORY_DRAFT_COMMAND_REPLAY_INVALID");
    }

    private InventoryDraftModels.DraftResponse post(DbInventoryDraftRepository.DraftRecord draft,
                                                     Actor actor,
                                                     boolean checkerDecision) {
        if (checkerDecision && draft.makerUserId() == actor.userId()) {
            throw conflict("INVENTORY_DRAFT_MAKER_CHECKER_REQUIRED",
                    "The maker cannot approve their own inventory draft");
        }
        JsonNode result = switch (draft.draftKind()) {
            case CATALOG_PRODUCT -> postCatalog(draft, actor);
            case PRODUCT_RECEIPT_NEW, PRODUCT_RECEIPT_EXISTING -> postReceipt(draft, actor);
            case PRODUCT_IMPORT -> postImport(draft, actor);
        };
        ObjectNode snapshot = objectMapper.createObjectNode();
        snapshot.put("draftId", draft.draftId());
        snapshot.put("draftNumber", draft.draftNumber());
        snapshot.put("draftKind", draft.draftKind().name());
        snapshot.put("workflowMode", draft.workflowMode());
        snapshot.put("payloadHash", draft.payloadHash());
        snapshot.put("makerUserId", draft.makerUserId());
        snapshot.put("approvedByUserId", actor.userId());
        snapshot.put("completedAt", OffsetDateTime.now().toString());
        snapshot.set("payload", draft.payload().deepCopy());
        snapshot.set("result", result.deepCopy());
        if (repository.complete(draft.companyId(), draft.branchId(), draft.draftId(),
                actor.userId(), actor.name(), draft.version(), snapshot, result) != 1) {
            throw versionConflict();
        }
        repository.insertActivity(draft.companyId(), draft.draftId(),
                checkerDecision ? "APPROVED_AND_COMPLETED" : "AUTO_APPROVED_AND_COMPLETED",
                InventoryDraftStatus.PENDING_APPROVAL, InventoryDraftStatus.COMPLETED,
                actor.userId(), actor.name(), null,
                objectMapper.valueToTree(Map.of("workflowMode", draft.workflowMode())));
        repository.releaseActiveIdentifiers(draft.companyId(), draft.draftId());
        return present(requireDraft(draft.companyId(), draft.branchId(), draft.draftId()), actor);
    }

    private void storeSnapshot(DbInventoryDraftRepository.DraftRecord draft,
                               JsonNode payload,
                               String payloadHash,
                               long version) {
        try {
            repository.storeNormalizedSnapshot(draft.companyId(), draft.draftId(), version, payload, payloadHash);
        } catch (DataIntegrityViolationException exception) {
            throw conflict("INVENTORY_DRAFT_IDENTIFIER_RESERVED",
                    "A SKU, barcode, serial, or IMEI is already active or reserved in another inventory draft");
        }
    }

    private JsonNode postReceipt(DbInventoryDraftRepository.DraftRecord draft, Actor actor) {
        ProductReceiptRequest request = tree(draft.payload().get("receiptRequest"), ProductReceiptRequest.class,
                "INVENTORY_DRAFT_RECEIPT_INVALID");
        request.setCompanyId(draft.companyId());
        request.setBranchId(draft.branchId());
        request.setIdempotencyKey("inventory-draft-post-" + draft.draftId());
        return objectMapper.valueToTree(receiptService.receiveProduct(actor.name(), request));
    }

    private JsonNode postCatalog(DbInventoryDraftRepository.DraftRecord draft, Actor actor) {
        InventoryCatalogProductSaveRequest request = tree(draft.payload().get("catalogRequest"),
                InventoryCatalogProductSaveRequest.class, "INVENTORY_DRAFT_CATALOG_INVALID");
        request.setCompanyId(draft.companyId());
        request.setBranchId(draft.branchId());
        request.setLifecycleStatus("ACTIVE");
        return objectMapper.valueToTree(catalogService.create(request, actor.name(), true));
    }

    private JsonNode postImport(DbInventoryDraftRepository.DraftRecord draft, Actor actor) {
        JsonNode batchNode = draft.payload().get("importBatchId");
        if (batchNode == null || !batchNode.canConvertToLong() || batchNode.asLong() <= 0) {
            throw badRequest("INVENTORY_DRAFT_IMPORT_BATCH_REQUIRED", "importBatchId is required");
        }
        JsonNode frozenFingerprint = draft.payload().get("importItemsFingerprint");
        if (frozenFingerprint != null && frozenFingerprint.isTextual()) {
            ProductImportRepository.EligibleRowsSnapshot currentSnapshot =
                    importRepository.eligibleRowsSnapshot(draft.companyId(), batchNode.asLong());
            int frozenCount = draft.payload().path("importItemCount").asInt(-1);
            if (!frozenFingerprint.asText().equals(currentSnapshot.fingerprint())
                    || frozenCount != currentSnapshot.count()) {
                throw conflict("INVENTORY_DRAFT_IMPORT_SNAPSHOT_CHANGED",
                        "The validated import rows changed after submission; withdraw and submit a new frozen batch");
            }
        } else {
            // Backward compatibility for approval drafts created before fingerprints were introduced.
            JsonNode frozenItems = draft.payload().path("importItems");
            JsonNode currentItems = objectMapper.valueToTree(
                    importRepository.eligibleRowsForImport(draft.companyId(), batchNode.asLong()));
            if (!frozenItems.isArray() || !hash(frozenItems).equals(hash(currentItems))) {
                throw conflict("INVENTORY_DRAFT_IMPORT_SNAPSHOT_CHANGED",
                        "The validated import rows changed after submission; withdraw and submit a new frozen batch");
            }
        }
        ProductImportConfirmRequest confirm = draft.payload().has("confirmRequest")
                ? tree(draft.payload().get("confirmRequest"), ProductImportConfirmRequest.class,
                    "INVENTORY_DRAFT_IMPORT_CONFIRM_INVALID")
                : new ProductImportConfirmRequest();
        return objectMapper.valueToTree(importConfirmService.confirm(actor.name(), draft.companyId(),
                draft.branchId(), batchNode.asLong(), confirm));
    }

    private void validatePayload(InventoryDraftKind kind, JsonNode payload, int companyId, int branchId) {
        if (payload == null || !payload.isObject()) {
            throw badRequest("INVENTORY_DRAFT_PAYLOAD_INVALID", "Draft payload must be a JSON object");
        }
        switch (kind) {
            case CATALOG_PRODUCT -> {
                InventoryCatalogProductSaveRequest request = tree(payload.get("catalogRequest"),
                        InventoryCatalogProductSaveRequest.class, "INVENTORY_DRAFT_CATALOG_INVALID");
                if (request.getCompanyId() != null && request.getCompanyId() != companyId
                        || request.getBranchId() != null && request.getBranchId() != branchId) {
                    throw badRequest("INVENTORY_DRAFT_SCOPE_MISMATCH", "Catalog payload scope does not match draft scope");
                }
                if ((request.getNameAr() == null || request.getNameAr().isBlank())
                        && (request.getNameEn() == null || request.getNameEn().isBlank())) {
                    throw badRequest("INVENTORY_DRAFT_PRODUCT_NAME_REQUIRED", "At least one product name is required");
                }
            }
            case PRODUCT_RECEIPT_NEW, PRODUCT_RECEIPT_EXISTING -> {
                ProductReceiptRequest request = tree(payload.get("receiptRequest"), ProductReceiptRequest.class,
                        "INVENTORY_DRAFT_RECEIPT_INVALID");
                if (request.getCompanyId() != companyId || request.getBranchId() != branchId) {
                    throw badRequest("INVENTORY_DRAFT_SCOPE_MISMATCH", "Receipt payload scope does not match draft scope");
                }
                ProductReceiptOperationMode expected = kind == InventoryDraftKind.PRODUCT_RECEIPT_NEW
                        ? ProductReceiptOperationMode.CREATE_PRODUCT_AND_RECEIVE
                        : ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT;
                if (request.getOperationMode() != expected || request.getReceipt() == null) {
                    throw badRequest("INVENTORY_DRAFT_RECEIPT_MODE_INVALID", "Receipt payload does not match draft kind");
                }
            }
            case PRODUCT_IMPORT -> {
                if (!payload.has("importBatchId") || payload.path("importBatchId").asLong() <= 0) {
                    throw badRequest("INVENTORY_DRAFT_IMPORT_BATCH_REQUIRED", "importBatchId is required");
                }
            }
        }
    }

    private ObjectNode clientPayload(JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            throw badRequest("INVENTORY_DRAFT_PAYLOAD_INVALID", "Draft payload must be a JSON object");
        }
        ObjectNode sanitized = ((ObjectNode) payload).deepCopy();
        sanitized.remove("productDraftSnapshot");
        sanitized.remove("existingProductSnapshot");
        return sanitized;
    }

    private ObjectNode prepareDraftPayload(InventoryDraftKind kind,
                                           ObjectNode clientPayload,
                                           int companyId,
                                           int branchId) {
        ObjectNode prepared = clientPayload.deepCopy();
        JsonNode productSnapshot = switch (kind) {
            case CATALOG_PRODUCT -> prepared.path("catalogRequest");
            case PRODUCT_RECEIPT_NEW -> prepared.path("receiptRequest").path("product");
            case PRODUCT_RECEIPT_EXISTING -> existingProductSnapshot(prepared, companyId, branchId);
            case PRODUCT_IMPORT -> null;
        };
        if (productSnapshot != null && productSnapshot.isObject() && !productSnapshot.isEmpty()) {
            prepared.set("productDraftSnapshot", productSnapshot.deepCopy());
            if (kind == InventoryDraftKind.PRODUCT_RECEIPT_EXISTING) {
                prepared.set("existingProductSnapshot", productSnapshot.deepCopy());
            }
        }
        return prepared;
    }

    private JsonNode existingProductSnapshot(ObjectNode payload, int companyId, int branchId) {
        long productId = payload.path("receiptRequest").path("existingProductId").asLong(0L);
        if (productId <= 0) {
            throw badRequest("EXISTING_PRODUCT_ID_REQUIRED",
                    "existingProductId is required for existing product receipts");
        }
        var receiptProduct = receiptRepository.findProductForUpdate(companyId, productId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PRODUCT_NOT_FOUND",
                        "Product was not found in active inventory for this tenant"));
        ObjectNode snapshot = objectMapper.valueToTree(catalogService.get(companyId, branchId, productId));
        snapshot.put("productId", receiptProduct.productId());
        snapshot.put("productName", receiptProduct.productName());
        if (!snapshot.hasNonNull("sku")) snapshot.put("sku", receiptProduct.sku());
        if (!snapshot.hasNonNull("barcode")) snapshot.put("barcode", receiptProduct.barcode());
        if (!snapshot.hasNonNull("trackingType") && receiptProduct.trackingType() != null) {
            snapshot.put("trackingType", receiptProduct.trackingType().name());
        }
        return snapshot;
    }

    private InventoryDraftModels.DraftResponse present(DbInventoryDraftRepository.DraftRecord record, Actor actor) {
        Set<String> actions = allowedActions(record, actor);
        return new InventoryDraftModels.DraftResponse(record.draftId(), record.draftNumber(), record.draftKind(),
                record.status(), record.companyId(), record.branchId(), record.payloadSchemaVersion(),
                responseValue(record.payload()), record.payloadHash(), record.workflowMode(), record.makerUserId(), record.makerName(),
                record.submittedByUserId(), record.submittedByName(), record.submittedAt(),
                record.approvedByUserId(), record.approvedByName(), record.approvedAt(),
                record.rejectedByUserId(), record.rejectedByName(), record.rejectedAt(),
                record.rejectionReason(), record.completedAt(), responseValue(record.completionSnapshot()),
                responseValue(record.resultPayload()),
                record.createdAt(), record.updatedAt(), record.version(), totalValue(record.payload()),
                record.makerUserId() == actor.userId(), actions);
    }

    private InventoryDraftModels.DraftSummary summary(DbInventoryDraftRepository.DraftRecord record, Actor actor) {
        boolean rejected = record.status() == InventoryDraftStatus.REJECTED;
        boolean approved = Set.of(InventoryDraftStatus.APPROVED, InventoryDraftStatus.IN_PROGRESS,
                InventoryDraftStatus.COMPLETED).contains(record.status());
        return new InventoryDraftModels.DraftSummary(record.draftId(), record.draftNumber(), record.draftKind(),
                record.status(), record.companyId(), record.branchId(), record.makerUserId(), record.makerName(),
                record.submittedAt(), record.createdAt(), record.updatedAt(), record.version(),
                totalValue(record.payload()), productName(record.payload()),
                rejected ? record.rejectedByUserId() : approved ? record.approvedByUserId() : null,
                rejected ? record.rejectedByName() : approved ? record.approvedByName() : null,
                rejected ? record.rejectedAt() : approved ? record.approvedAt() : record.updatedAt(),
                rejected ? record.rejectionReason() : null,
                record.makerUserId() == actor.userId(), allowedActions(record, actor));
    }

    private Set<String> allowedActions(DbInventoryDraftRepository.DraftRecord record, Actor actor) {
        EnumSet<DraftAction> actions = EnumSet.noneOf(DraftAction.class);
        boolean maker = record.makerUserId() == actor.userId();
        if (record.status() == InventoryDraftStatus.DRAFT && maker) {
            if (hasCapability(actor, record, "inventory.draft.edit")) actions.add(DraftAction.EDIT);
            if (hasCapability(actor, record, "inventory.draft.submit")) actions.add(DraftAction.SUBMIT);
            if (hasCapability(actor, record, "inventory.draft.cancel")) actions.add(DraftAction.CANCEL);
        } else if (record.status() == InventoryDraftStatus.PENDING_APPROVAL) {
            if (maker && hasCapability(actor, record, "inventory.draft.submit")) {
                actions.add(DraftAction.WITHDRAW);
            }
            boolean costRead = hasCapability(actor, record, "inventory.pricing.cost.read");
            boolean checker = !maker && costRead
                    && hasCapability(actor, record, "inventory.draft.approve");
            if (checker && hasResolvableProductReference(record)) actions.add(DraftAction.APPROVE);
            if (checker && hasCapability(actor, record, "inventory.draft.reject")) {
                actions.add(DraftAction.REJECT);
            }
            if (checker && hasCapability(actor, record, "inventory.draft.cancel")) {
                actions.add(DraftAction.CANCEL);
            }
        } else if (Set.of(InventoryDraftStatus.REJECTED, InventoryDraftStatus.CANCELLED,
                InventoryDraftStatus.COMPLETED).contains(record.status())
                && hasCapability(actor, record, "inventory.draft.create")) {
            actions.add(DraftAction.CLONE);
        }
        return actions.stream().map(Enum::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private boolean hasResolvableProductReference(DbInventoryDraftRepository.DraftRecord record) {
        if (record.draftKind() != InventoryDraftKind.PRODUCT_RECEIPT_EXISTING) return true;
        JsonNode productId = record.payload().path("existingProductSnapshot").path("productId");
        return productId.canConvertToLong() && productId.asLong() > 0;
    }

    private boolean hasCapability(Actor actor,
                                  DbInventoryDraftRepository.DraftRecord record,
                                  String capability) {
        return authorizationService.hasAuthenticatedCapability(actor.name(), record.companyId(),
                record.branchId(), capability);
    }

    private int eligibleCheckerCount(int companyId, int branchId, int excludedUserId) {
        return (int) dbUsers.getUsersForCompany(companyId, branchId).stream()
                .filter(user -> user.getUserId() != excludedUserId)
                .filter(user -> authorizationService.hasAuthenticatedCapability(user.getUserName(), companyId,
                        branchId, "inventory.draft.approve"))
                .filter(user -> authorizationService.hasAuthenticatedCapability(user.getUserName(), companyId,
                        branchId, "inventory.pricing.cost.read"))
                .count();
    }

    private void requireApprovalCapabilities(Actor actor, int companyId, int branchId) {
        authorizationService.assertAuthenticatedCapability(actor.name(), companyId, branchId,
                "inventory.draft.approve");
        authorizationService.assertAuthenticatedCapability(actor.name(), companyId, branchId,
                "inventory.pricing.cost.read");
    }

    private DbInventoryDraftRepository.DraftRecord requireDraft(int companyId, int branchId, long draftId) {
        validateScope(companyId, branchId);
        TenantSqlIdentifiers.requirePositive(draftId, "draftId");
        return repository.findById(companyId, branchId, draftId).orElseThrow(this::notFound);
    }

    private void requireMaker(DbInventoryDraftRepository.DraftRecord draft, Actor actor) {
        if (draft.makerUserId() != actor.userId()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "INVENTORY_DRAFT_NOT_FOUND",
                    "Inventory draft was not found in the selected branch");
        }
    }

    private Actor actor(String principalName) {
        String normalized = normalizePrincipal(principalName);
        User user = dbUsers.getUserByUserNameOrEmail(normalized);
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATED_USER_NOT_FOUND",
                    "Authenticated user identity could not be resolved");
        }
        return new Actor(user.getUserId(), user.getUserName());
    }

    private String normalizePrincipal(String value) {
        if (value == null || value.isBlank()) return "";
        int separator = value.indexOf(" : ");
        return (separator < 0 ? value : value.substring(0, separator)).trim();
    }

    private void validateScope(int companyId, int branchId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
    }

    private void requireSameCreate(DbInventoryDraftRepository.DraftRecord record,
                                   InventoryDraftKind kind,
                                   String payloadHash) {
        if (record.draftKind() != kind || !record.payloadHash().equals(payloadHash)) {
            throw conflict("IDEMPOTENCY_KEY_PAYLOAD_CONFLICT",
                    "The same idempotency key was already used with a different inventory draft payload");
        }
    }

    private BigDecimal totalValue(JsonNode payload) {
        JsonNode receipt = payload.path("receiptRequest").path("receipt");
        if (receipt.isMissingNode()) return BigDecimal.ZERO;
        try {
            return receipt.path("unitCost").decimalValue()
                    .multiply(BigDecimal.valueOf(receipt.path("quantity").asLong()))
                    .setScale(4, RoundingMode.HALF_UP);
        } catch (RuntimeException exception) {
            return BigDecimal.ZERO;
        }
    }

    private String productName(JsonNode payload) {
        JsonNode frozenProduct = payload.path("productDraftSnapshot");
        if (frozenProduct.hasNonNull("productName")) return frozenProduct.path("productName").asText();
        if (frozenProduct.hasNonNull("nameEn") && !frozenProduct.path("nameEn").asText().isBlank()) return frozenProduct.path("nameEn").asText();
        if (frozenProduct.hasNonNull("nameAr")) return frozenProduct.path("nameAr").asText();
        JsonNode receiptProduct = payload.path("receiptRequest").path("product");
        if (receiptProduct.hasNonNull("productName")) return receiptProduct.path("productName").asText();
        JsonNode existingProduct = payload.path("existingProductSnapshot");
        if (existingProduct.hasNonNull("productName")) return existingProduct.path("productName").asText();
        JsonNode catalog = payload.path("catalogRequest");
        if (catalog.hasNonNull("nameEn") && !catalog.path("nameEn").asText().isBlank()) return catalog.path("nameEn").asText();
        if (catalog.hasNonNull("nameAr")) return catalog.path("nameAr").asText();
        if (payload.hasNonNull("importBatchId")) return "Import batch #" + payload.path("importBatchId").asLong();
        if (payload.path("receiptRequest").hasNonNull("existingProductId")) {
            return "Product #" + payload.path("receiptRequest").path("existingProductId").asLong();
        }
        return null;
    }

    private Object responseValue(JsonNode value) {
        return value == null ? null : objectMapper.convertValue(value, Object.class);
    }

    private <T> T tree(JsonNode node, Class<T> type, String code) {
        if (node == null || node.isNull() || !node.isObject()) {
            throw badRequest(code, "Required draft payload section is missing");
        }
        try { return objectMapper.treeToValue(node, type); }
        catch (Exception exception) { throw badRequest(code, "Draft payload could not be parsed"); }
    }

    private String hash(JsonNode payload) {
        try {
            byte[] bytes = canonicalObjectMapper.writeValueAsBytes(payload);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception exception) {
            throw internal("INVENTORY_DRAFT_HASH_FAILED", "Inventory draft payload could not be hashed");
        }
    }

    private String draftNumber(InventoryDraftKind kind) {
        return "DRF-" + Year.now().getValue() + "-" + kind.name().substring(0, 3) + "-" +
                UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }
    private String requiredKey(String value) {
        if (value == null || value.isBlank()) throw badRequest("IDEMPOTENCY_KEY_REQUIRED", "idempotencyKey is required");
        return value.trim();
    }
    private String requiredReason(String value) {
        if (value == null || value.isBlank()) throw badRequest("INVENTORY_DRAFT_REASON_REQUIRED", "A reason is required");
        return value.trim();
    }
    private String normalizeMode(String value) {
        String mode = value == null ? MAKER_CHECKER : value.trim().toUpperCase(Locale.ROOT);
        if (!Set.of(MAKER_CHECKER, DIRECT_POST).contains(mode)) {
            throw badRequest("INVENTORY_DRAFT_POLICY_INVALID", "workflowMode must be MAKER_CHECKER or DIRECT_POST");
        }
        return mode;
    }
    private ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "INVENTORY_DRAFT_NOT_FOUND", "Inventory draft was not found in the selected branch"); }
    private ApiException versionConflict() { return conflict("INVENTORY_DRAFT_VERSION_CONFLICT", "Inventory draft changed; reload and retry with the current version"); }
    private ApiException statusConflict(String action, InventoryDraftStatus status) { return conflict("INVENTORY_DRAFT_STATUS_CONFLICT", "Cannot " + action + " while inventory draft is " + status); }
    private ApiException badRequest(String code, String message) { return new ApiException(HttpStatus.BAD_REQUEST, code, message); }
    private ApiException conflict(String code, String message) { return new ApiException(HttpStatus.CONFLICT, code, message); }
    private ApiException internal(String code, String message) { return new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, code, message); }

    private enum DraftAction { EDIT, SUBMIT, WITHDRAW, APPROVE, REJECT, CANCEL, CLONE }
    private record Actor(int userId, String name) { }
}
