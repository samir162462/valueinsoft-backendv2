package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryOperation.DbInventoryOperationRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentStatus;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentType;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationAction;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationModels;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryQuantityDirection;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class InventoryOperationService {

    private static final long MAX_PAGE_OFFSET = 1_000_000L;

    private final DbInventoryOperationRepository repository;
    private final AuthorizationService authorizationService;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalObjectMapper;

    public InventoryOperationService(DbInventoryOperationRepository repository,
                                     AuthorizationService authorizationService,
                                     ObjectMapper objectMapper) {
        this.repository = repository;
        this.authorizationService = authorizationService;
        this.objectMapper = objectMapper;
        this.canonicalObjectMapper = objectMapper.copy()
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    @Transactional
    public CommandResult createDraft(String actorName, InventoryOperationModels.CreateRequest request) {
        validateCreate(request);
        String actor = normalizeActor(actorName);
        String key = request.idempotencyKey().trim();
        // Idempotency is a property of the submitted command, not of mutable
        // catalog state. Calculate and check the request-only hash before
        // looking up products so a completed response can still be replayed
        // after a product is archived or its catalog metadata changes.
        String requestHash = hash(canonicalCreatePayload(request));

        repository.claimCommand(
                request.companyId(), request.branchId(), null, CommandType.CREATE.name(),
                key, requestHash, actor);
        DbInventoryOperationRepository.CommandRecord command = repository.findCommandForUpdate(
                        request.companyId(), request.branchId(), CommandType.CREATE.name(), key)
                .orElseThrow(() -> internal("INVENTORY_OPERATION_COMMAND_MISSING",
                        "Inventory operation command state could not be locked"));
        InventoryOperationModels.DetailResponse replay = replay(command, requestHash);
        if (replay != null) {
            return new CommandResult(withActions(actor, replay), true);
        }

        Map<Long, String> baseUoms = resolveBaseUoms(request);

        LocalDate documentDate = request.documentDate() == null ? LocalDate.now() : request.documentDate();
        String documentNumber = repository.nextDocumentNumber(
                request.companyId(), request.branchId(), request.documentType(), documentDate);
        long documentId = repository.insertDocument(
                request.companyId(),
                request.branchId(),
                documentNumber,
                request.documentType(),
                request.documentType().approvalRequired(),
                request.sourceBranchId(),
                request.destinationBranchId(),
                documentDate,
                normalizeUpper(request.partyType()),
                request.partyId(),
                normalizeCurrency(request.currencyCode()),
                blankToNull(request.notes()),
                actor);
        if (documentId <= 0) {
            throw conflict("INVENTORY_OPERATION_CREATE_CONFLICT",
                    "Inventory operation could not be created exactly once");
        }

        int lineNumber = 1;
        for (InventoryOperationModels.LineRequest line : request.lines()) {
            InventoryQuantityDirection direction = resolveDirection(request.documentType(), line.direction());
            JsonNode metadata = line.metadata() == null
                    ? objectMapper.createObjectNode()
                    : objectMapper.valueToTree(line.metadata());
            repository.insertLine(
                    request.companyId(), documentId, lineNumber++, line, direction,
                    effectiveBaseUom(line, baseUoms), metadata);
        }
        for (InventoryOperationModels.AttachmentRequest attachment :
                request.attachments() == null ? List.<InventoryOperationModels.AttachmentRequest>of() : request.attachments()) {
            validateAttachment(attachment);
            repository.insertAttachment(request.companyId(), documentId, attachment, actor);
        }
        repository.insertActivity(
                request.companyId(), documentId, "CREATED", null, InventoryDocumentStatus.DRAFT,
                actor, null, objectMapper.valueToTree(Map.of("documentNumber", documentNumber)));

        InventoryOperationModels.DetailResponse response =
                detailInternal(actor, request.companyId(), request.branchId(), documentId);
        completeCommand(request.companyId(), command.commandId(), documentId, response);
        return new CommandResult(response, false);
    }

    @Transactional(readOnly = true)
    public InventoryOperationModels.PageResponse list(String actorName,
                                                       int companyId,
                                                       int branchId,
                                                       InventoryDocumentStatus status,
                                                       InventoryDocumentType type,
                                                       String search,
                                                       int page,
                                                       int size) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        int safeSize = Math.max(1, Math.min(size, 200));
        int maximumPage = (int) (MAX_PAGE_OFFSET / safeSize);
        int safePage = Math.min(Math.max(0, page), maximumPage);
        ActionPermissions permissions = permissions(actorName, companyId, branchId);
        List<InventoryOperationModels.SummaryResponse> items = repository.list(
                        companyId, branchId, status, type, search, safePage, safeSize)
                .stream()
                .map(item -> presentSummary(item, permissions))
                .toList();
        long total = repository.count(companyId, branchId, status, type, search);
        int totalPages = total == 0 ? 0 : (int) Math.ceil((double) total / safeSize);
        return new InventoryOperationModels.PageResponse(items, safePage, safeSize, total, totalPages);
    }

    @Transactional(readOnly = true)
    public InventoryOperationModels.DetailResponse detail(String actorName,
                                                           int companyId,
                                                           int branchId,
                                                           long documentId) {
        return detailInternal(actorName, companyId, branchId, documentId);
    }

    @Transactional(readOnly = true)
    public List<InventoryOperationModels.ActivityResponse> activity(String actorName,
                                                                    int companyId,
                                                                    int branchId,
                                                                    long documentId) {
        requireDocument(companyId, branchId, documentId);
        permissions(actorName, companyId, branchId);
        return repository.findActivity(companyId, documentId);
    }

    @Transactional
    public CommandResult submit(String actorName,
                                int companyId,
                                int branchId,
                                long documentId,
                                InventoryOperationModels.TransitionRequest request) {
        return transition(actorName, companyId, branchId, documentId, request, CommandType.SUBMIT);
    }

    @Transactional
    public CommandResult approve(String actorName,
                                 int companyId,
                                 int branchId,
                                 long documentId,
                                 InventoryOperationModels.TransitionRequest request) {
        return transition(actorName, companyId, branchId, documentId, request, CommandType.APPROVE);
    }

    @Transactional
    public CommandResult start(String actorName,
                               int companyId,
                               int branchId,
                               long documentId,
                               InventoryOperationModels.TransitionRequest request) {
        return transition(actorName, companyId, branchId, documentId, request, CommandType.START);
    }

    @Transactional
    public CommandResult cancel(String actorName,
                                int companyId,
                                int branchId,
                                long documentId,
                                InventoryOperationModels.TransitionRequest request) {
        return transition(actorName, companyId, branchId, documentId, request, CommandType.CANCEL);
    }

    private CommandResult transition(String actorName,
                                     int companyId,
                                     int branchId,
                                     long documentId,
                                     InventoryOperationModels.TransitionRequest request,
                                     CommandType commandType) {
        validateTransition(companyId, branchId, documentId, request);
        String actor = normalizeActor(actorName);
        String key = request.idempotencyKey().trim();
        String requestHash = hash(new CanonicalTransitionPayload(
                documentId,
                commandType.name(),
                request.expectedVersion(),
                blankToNull(request.reason())));
        repository.claimCommand(
                companyId, branchId, documentId, commandType.name(), key, requestHash, actor);
        DbInventoryOperationRepository.CommandRecord command = repository.findCommandForUpdate(
                        companyId, branchId, commandType.name(), key)
                .orElseThrow(() -> internal("INVENTORY_OPERATION_COMMAND_MISSING",
                        "Inventory operation command state could not be locked"));
        InventoryOperationModels.DetailResponse replay = replay(command, requestHash);
        if (replay != null) {
            return new CommandResult(withActions(actor, replay), true);
        }

        DbInventoryOperationRepository.DocumentHeader header = repository.findHeaderForUpdate(
                        companyId, branchId, documentId)
                .orElseThrow(this::notFound);
        if (header.version() != request.expectedVersion()) {
            throw conflict("INVENTORY_OPERATION_VERSION_CONFLICT",
                    "Inventory operation changed; reload and retry with the current version");
        }

        InventoryDocumentStatus target = targetStatus(commandType, header);
        int updated = repository.transition(
                companyId, branchId, documentId, header.status(), target, header.version(),
                commandType.name(), actor, request.reason());
        if (updated != 1) {
            throw conflict("INVENTORY_OPERATION_VERSION_CONFLICT",
                    "Inventory operation changed; reload and retry with the current version");
        }

        recordApproval(companyId, documentId, commandType, header.status(), target, actor, request.reason());
        repository.insertActivity(
                companyId, documentId, eventType(commandType), header.status(), target,
                actor, request.reason(), objectMapper.createObjectNode());
        InventoryOperationModels.DetailResponse response =
                detailInternal(actor, companyId, branchId, documentId);
        completeCommand(companyId, command.commandId(), documentId, response);
        return new CommandResult(response, false);
    }

    private InventoryDocumentStatus targetStatus(
            CommandType commandType,
            DbInventoryOperationRepository.DocumentHeader header) {
        return switch (commandType) {
            case SUBMIT -> {
                requireStatus(header.status(), InventoryDocumentStatus.DRAFT, commandType);
                yield header.approvalRequired()
                        ? InventoryDocumentStatus.PENDING_APPROVAL
                        : InventoryDocumentStatus.APPROVED;
            }
            case APPROVE -> {
                requireStatus(header.status(), InventoryDocumentStatus.PENDING_APPROVAL, commandType);
                yield InventoryDocumentStatus.APPROVED;
            }
            case START -> {
                requireStatus(header.status(), InventoryDocumentStatus.APPROVED, commandType);
                yield InventoryDocumentStatus.IN_PROGRESS;
            }
            case CANCEL -> {
                if (!Set.of(
                        InventoryDocumentStatus.DRAFT,
                        InventoryDocumentStatus.PENDING_APPROVAL,
                        InventoryDocumentStatus.APPROVED,
                        InventoryDocumentStatus.IN_PROGRESS).contains(header.status())) {
                    throw statusConflict(commandType, header.status());
                }
                yield InventoryDocumentStatus.CANCELLED;
            }
            case CREATE -> throw new IllegalStateException("CREATE is not a transition");
        };
    }

    private void requireStatus(InventoryDocumentStatus actual,
                               InventoryDocumentStatus expected,
                               CommandType commandType) {
        if (actual != expected) {
            throw statusConflict(commandType, actual);
        }
    }

    private ApiException statusConflict(CommandType commandType, InventoryDocumentStatus actual) {
        return conflict("INVENTORY_OPERATION_STATUS_CONFLICT",
                commandType.name() + " is not allowed while the inventory operation is " + actual.name());
    }

    private void recordApproval(int companyId,
                                long documentId,
                                CommandType commandType,
                                InventoryDocumentStatus fromStatus,
                                InventoryDocumentStatus toStatus,
                                String actor,
                                String reason) {
        switch (commandType) {
            case SUBMIT -> repository.insertApproval(
                    companyId, documentId,
                    toStatus == InventoryDocumentStatus.APPROVED ? "AUTO_APPROVED" : "SUBMITTED",
                    fromStatus, toStatus, actor, reason);
            case APPROVE -> repository.insertApproval(
                    companyId, documentId, "APPROVED", fromStatus, toStatus, actor, reason);
            case CANCEL -> repository.insertApproval(
                    companyId, documentId, "CANCELLED", fromStatus, toStatus, actor, reason);
            default -> {
            }
        }
    }

    private String eventType(CommandType commandType) {
        return switch (commandType) {
            case SUBMIT -> "SUBMITTED";
            case APPROVE -> "APPROVED";
            case START -> "STARTED";
            case CANCEL -> "CANCELLED";
            case CREATE -> "CREATED";
        };
    }

    private InventoryOperationModels.DetailResponse detailInternal(String actorName,
                                                                    int companyId,
                                                                    int branchId,
                                                                    long documentId) {
        InventoryOperationModels.SummaryResponse summary = requireDocument(companyId, branchId, documentId);
        ActionPermissions permissions = permissions(actorName, companyId, branchId);
        InventoryOperationModels.SummaryResponse authorized = presentSummary(summary, permissions);
        List<InventoryOperationModels.LineResponse> lines = repository.findLines(companyId, documentId);
        if (!permissions.costRead()) {
            lines = lines.stream().map(this::redactLineCost).toList();
        }
        return InventoryOperationModels.DetailResponse.from(
                authorized,
                lines,
                repository.findAttachments(companyId, documentId));
    }

    private InventoryOperationModels.DetailResponse withActions(
            String actorName,
            InventoryOperationModels.DetailResponse response) {
        InventoryOperationModels.SummaryResponse summary = new InventoryOperationModels.SummaryResponse(
                response.documentId(), response.documentNumber(), response.documentType(), response.status(),
                response.approvalRequired(), response.companyId(), response.branchId(), response.sourceBranchId(),
                response.destinationBranchId(), response.documentDate(), response.partyType(), response.partyId(),
                response.partyName(), response.totalLines(), response.requestedQuantity(),
                response.processedQuantity(), response.remainingQuantity(), response.currencyCode(),
                response.totalValue(), response.notes(), response.createdBy(), response.createdAt(),
                response.updatedAt(), response.backorderOfDocumentId(),
                response.backorderDocumentId(), response.reversalOfDocumentId(),
                response.reversalDocumentId(), response.version(), Set.of());
        ActionPermissions permissions =
                permissions(actorName, response.companyId(), response.branchId());
        List<InventoryOperationModels.LineResponse> lines = response.lines();
        if (!permissions.costRead()) {
            lines = lines.stream().map(this::redactLineCost).toList();
        }
        return InventoryOperationModels.DetailResponse.from(
                presentSummary(summary, permissions), lines, response.attachments());
    }

    InventoryOperationModels.DetailResponse presentReplay(
            String actorName,
            InventoryOperationModels.DetailResponse response) {
        return withActions(actorName, response);
    }

    private InventoryOperationModels.SummaryResponse requireDocument(
            int companyId, int branchId, long documentId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        TenantSqlIdentifiers.requirePositive(documentId, "documentId");
        return repository.findSummary(companyId, branchId, documentId)
                .orElseThrow(this::notFound);
    }

    private ActionPermissions permissions(String actorName, int companyId, int branchId) {
        return new ActionPermissions(
                authorizationService.hasAuthenticatedCapability(
                        actorName, companyId, branchId, "inventory.operation.submit"),
                authorizationService.hasAuthenticatedCapability(
                        actorName, companyId, branchId, "inventory.operation.approve"),
                authorizationService.hasAuthenticatedCapability(
                        actorName, companyId, branchId, "inventory.operation.start"),
                authorizationService.hasAuthenticatedCapability(
                        actorName, companyId, branchId, "inventory.operation.cancel"),
                authorizationService.hasAuthenticatedCapability(
                        actorName, companyId, branchId, "inventory.pricing.cost.read"));
    }

    private InventoryOperationModels.SummaryResponse presentSummary(
            InventoryOperationModels.SummaryResponse summary,
            ActionPermissions permissions) {
        InventoryOperationModels.SummaryResponse presented = summary;
        if (!permissions.costRead()) {
            presented = new InventoryOperationModels.SummaryResponse(
                    summary.documentId(), summary.documentNumber(), summary.documentType(),
                    summary.status(), summary.approvalRequired(), summary.companyId(),
                    summary.branchId(), summary.sourceBranchId(), summary.destinationBranchId(),
                    summary.documentDate(), summary.partyType(), summary.partyId(), summary.partyName(),
                    summary.totalLines(), summary.requestedQuantity(), summary.processedQuantity(),
                    summary.remainingQuantity(), summary.currencyCode(), null, summary.notes(),
                    summary.createdBy(), summary.createdAt(), summary.updatedAt(),
                    summary.backorderOfDocumentId(), summary.backorderDocumentId(),
                    summary.reversalOfDocumentId(), summary.reversalDocumentId(),
                    summary.version(), Set.of());
        }
        return presented.withAllowedActions(allowedActions(presented.status(), permissions));
    }

    private InventoryOperationModels.LineResponse redactLineCost(
            InventoryOperationModels.LineResponse line) {
        return new InventoryOperationModels.LineResponse(
                line.lineId(), line.lineNumber(), line.productId(), line.productName(),
                line.sku(), line.trackingType(), line.direction(), line.uomCode(),
                line.requestedQuantity(), line.processedQuantity(), line.remainingQuantity(),
                null, line.reasonCode(), line.sourceDocumentLineId(), line.metadata(), line.version());
    }

    private Set<InventoryOperationAction> allowedActions(
            InventoryDocumentStatus status, ActionPermissions permissions) {
        EnumSet<InventoryOperationAction> actions = EnumSet.noneOf(InventoryOperationAction.class);
        switch (status) {
            case DRAFT -> {
                if (permissions.submit()) actions.add(InventoryOperationAction.SUBMIT);
                if (permissions.cancel()) actions.add(InventoryOperationAction.CANCEL);
            }
            case PENDING_APPROVAL -> {
                if (permissions.approve()) actions.add(InventoryOperationAction.APPROVE);
                if (permissions.cancel()) actions.add(InventoryOperationAction.CANCEL);
            }
            case APPROVED -> {
                if (permissions.start()) actions.add(InventoryOperationAction.START);
                if (permissions.cancel()) actions.add(InventoryOperationAction.CANCEL);
            }
            case IN_PROGRESS -> {
                if (permissions.cancel()) actions.add(InventoryOperationAction.CANCEL);
            }
            case COMPLETED, CANCELLED, REVERSED -> {
            }
        }
        return Set.copyOf(actions);
    }

    private InventoryOperationModels.DetailResponse replay(
            DbInventoryOperationRepository.CommandRecord command, String requestHash) {
        if (!requestHash.equals(command.requestHash())) {
            throw conflict("IDEMPOTENCY_KEY_PAYLOAD_CONFLICT",
                    "The same idempotency key was already used with a different inventory operation payload");
        }
        if (!"COMPLETED".equalsIgnoreCase(command.status()) || command.responsePayload() == null) {
            return null;
        }
        try {
            return objectMapper.treeToValue(
                    command.responsePayload(), InventoryOperationModels.DetailResponse.class);
        } catch (Exception exception) {
            throw internal("INVENTORY_OPERATION_REPLAY_INVALID",
                    "Stored inventory operation response could not be replayed");
        }
    }

    private void completeCommand(int companyId,
                                 long commandId,
                                 long documentId,
                                 InventoryOperationModels.DetailResponse response) {
        if (repository.completeCommand(
                companyId, commandId, documentId, objectMapper.valueToTree(response)) != 1) {
            throw internal("INVENTORY_OPERATION_COMMAND_COMPLETE_FAILED",
                    "Inventory operation response could not be persisted for replay");
        }
    }

    private void validateCreate(InventoryOperationModels.CreateRequest request) {
        TenantSqlIdentifiers.requirePositive(request.companyId(), "companyId");
        TenantSqlIdentifiers.requirePositive(request.branchId(), "branchId");
        if (request.documentType() == InventoryDocumentType.INTERNAL_TRANSFER) {
            if (request.sourceBranchId() == null || request.destinationBranchId() == null) {
                throw badRequest("INVENTORY_TRANSFER_BRANCH_REQUIRED",
                        "Internal transfers require sourceBranchId and destinationBranchId");
            }
            if (request.sourceBranchId().equals(request.destinationBranchId())) {
                throw badRequest("INVENTORY_TRANSFER_BRANCH_CONFLICT",
                        "Internal transfer source and destination branches must differ");
            }
            if (request.sourceBranchId() != request.branchId()) {
                throw badRequest("INVENTORY_TRANSFER_SOURCE_SCOPE_INVALID",
                        "Internal transfer sourceBranchId must equal branchId");
            }
        } else if (request.sourceBranchId() != null || request.destinationBranchId() != null) {
            throw badRequest("INVENTORY_OPERATION_BRANCH_FIELDS_INVALID",
                    "sourceBranchId and destinationBranchId are only valid for internal transfers");
        }
        if ((request.partyType() == null) != (request.partyId() == null)) {
            throw badRequest("INVENTORY_OPERATION_PARTY_INVALID",
                    "partyType and partyId must be supplied together");
        }
        for (InventoryOperationModels.LineRequest line : request.lines()) {
            if (line.requestedQuantity() != null
                    && line.requestedQuantity().stripTrailingZeros().scale() > 0) {
                throw unprocessable(
                        "INVENTORY_QUANTITY_FRACTION_UNSUPPORTED",
                        "Fractional inventory quantities are not supported until decimal-safe legacy readers are migrated");
            }
            resolveDirection(request.documentType(), line.direction());
        }
    }

    private Map<Long, String> resolveBaseUoms(
            InventoryOperationModels.CreateRequest request) {
        Set<Long> productIds = request.lines().stream()
                .map(InventoryOperationModels.LineRequest::productId)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, String> baseUoms =
                repository.findProductBaseUoms(request.companyId(), productIds);
        if (baseUoms.size() != productIds.size()) {
            throw badRequest(
                    "INVENTORY_PRODUCT_NOT_FOUND",
                    "One or more inventory products do not exist");
        }
        for (InventoryOperationModels.LineRequest line : request.lines()) {
            effectiveBaseUom(line, baseUoms);
        }
        return baseUoms;
    }

    private String effectiveBaseUom(
            InventoryOperationModels.LineRequest line,
            Map<Long, String> baseUoms) {
        String base = normalizeUpper(baseUoms.get(line.productId()));
        if (base == null) {
            throw badRequest(
                    "INVENTORY_PRODUCT_BASE_UOM_MISSING",
                    "Inventory product has no base unit");
        }
        String requested = normalizeUpper(line.uomCode());
        if (requested != null && !requested.equals(base)) {
            throw unprocessable(
                    "INVENTORY_UOM_ADAPTER_REQUIRED",
                    "Document lines must use the product base unit until UOM conversion posting is available");
        }
        return base;
    }

    private void validateTransition(int companyId,
                                    int branchId,
                                    long documentId,
                                    InventoryOperationModels.TransitionRequest request) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        TenantSqlIdentifiers.requirePositive(documentId, "documentId");
        if (request == null || request.expectedVersion() == null || request.expectedVersion() < 0) {
            throw badRequest("EXPECTED_VERSION_INVALID", "expectedVersion must be zero or greater");
        }
        if (request.idempotencyKey() == null || request.idempotencyKey().isBlank()) {
            throw badRequest("IDEMPOTENCY_KEY_REQUIRED", "idempotencyKey is required");
        }
    }

    private InventoryQuantityDirection resolveDirection(
            InventoryDocumentType type, InventoryQuantityDirection requested) {
        InventoryQuantityDirection fixed = type.defaultDirection();
        if (fixed != null && requested != null && requested != fixed) {
            throw badRequest("INVENTORY_OPERATION_DIRECTION_INVALID",
                    type.name() + " lines must use " + fixed.name() + " direction");
        }
        if (fixed != null) {
            return fixed;
        }
        if (requested == null) {
            throw badRequest("INVENTORY_OPERATION_DIRECTION_REQUIRED",
                    type.name() + " lines require an IN or OUT direction");
        }
        return requested;
    }

    private void validateAttachment(InventoryOperationModels.AttachmentRequest attachment) {
        String type = attachment.attachmentType() == null
                ? "DOCUMENT" : attachment.attachmentType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("DOCUMENT", "IMAGE", "CERTIFICATE").contains(type)) {
            throw badRequest("INVENTORY_OPERATION_ATTACHMENT_TYPE_INVALID",
                    "attachmentType must be DOCUMENT, IMAGE, or CERTIFICATE");
        }
    }

    private String hash(Object value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    canonicalObjectMapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte item : digest) result.append(String.format("%02x", item));
            return result.toString();
        } catch (Exception exception) {
            throw badRequest("REQUEST_HASH_FAILED", "Inventory operation request could not be hashed");
        }
    }

    private CanonicalCreatePayload canonicalCreatePayload(
            InventoryOperationModels.CreateRequest request) {
        List<CanonicalLinePayload> lines = request.lines().stream()
                .map(line -> new CanonicalLinePayload(
                        line.productId(),
                        resolveDirection(request.documentType(), line.direction()).name(),
                        canonicalDecimal(line.requestedQuantity()),
                        normalizeUpper(line.uomCode()),
                        blankToNull(line.reasonCode()),
                        line.metadata() == null ? Map.of() : line.metadata()))
                .toList();
        List<CanonicalAttachmentPayload> attachments =
                (request.attachments() == null
                        ? List.<InventoryOperationModels.AttachmentRequest>of()
                        : request.attachments()).stream()
                        .map(attachment -> new CanonicalAttachmentPayload(
                                normalizeUpper(attachment.attachmentType()) == null
                                        ? "DOCUMENT" : normalizeUpper(attachment.attachmentType()),
                                blankToNull(attachment.fileName()),
                                blankToNull(attachment.fileUrl()),
                                blankToNull(attachment.mimeType())))
                        .toList();
        return new CanonicalCreatePayload(
                request.companyId(),
                request.branchId(),
                request.documentType().name(),
                request.sourceBranchId(),
                request.destinationBranchId(),
                request.documentDate(),
                normalizeUpper(request.partyType()),
                request.partyId(),
                normalizeCurrency(request.currencyCode()),
                blankToNull(request.notes()),
                lines,
                attachments);
    }

    private java.math.BigDecimal canonicalDecimal(java.math.BigDecimal value) {
        if (value == null || value.signum() == 0) {
            return java.math.BigDecimal.ZERO;
        }
        return value.stripTrailingZeros();
    }

    private String normalizeActor(String actorName) {
        if (actorName == null || actorName.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACTOR_REQUIRED",
                    "Authenticated actor is required");
        }
        String actor = actorName.trim();
        return actor.length() <= 120 ? actor : actor.substring(0, 120);
    }

    private String normalizeCurrency(String value) {
        return value == null || value.isBlank() ? "EGP" : value.trim().toUpperCase(Locale.ROOT);
    }

    private String normalizeUpper(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "INVENTORY_OPERATION_NOT_FOUND",
                "Inventory operation was not found in the selected branch");
    }

    private ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    private ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private ApiException unprocessable(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }

    private ApiException internal(String code, String message) {
        return new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, code, message);
    }

    public record CommandResult(InventoryOperationModels.DetailResponse response, boolean replay) {
    }

    private record ActionPermissions(boolean submit,
                                     boolean approve,
                                     boolean start,
                                     boolean cancel,
                                     boolean costRead) {
    }

    private record CanonicalCreatePayload(
            int companyId,
            int branchId,
            String documentType,
            Integer sourceBranchId,
            Integer destinationBranchId,
            LocalDate documentDate,
            String partyType,
            Long partyId,
            String currencyCode,
            String notes,
            List<CanonicalLinePayload> lines,
            List<CanonicalAttachmentPayload> attachments) {
    }

    private record CanonicalLinePayload(
            long productId,
            String direction,
            java.math.BigDecimal requestedQuantity,
            String uomCode,
            String reasonCode,
            Map<String, Object> metadata) {
    }

    private record CanonicalAttachmentPayload(
            String attachmentType,
            String fileName,
            String fileUrl,
            String mimeType) {
    }

    private record CanonicalTransitionPayload(
            long documentId,
            String commandType,
            long expectedVersion,
            String reason) {
    }

    private enum CommandType {
        CREATE,
        SUBMIT,
        APPROVE,
        START,
        CANCEL
    }
}
