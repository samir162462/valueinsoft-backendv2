package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryOperation.DbInventoryOperationRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentStatus;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentType;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationModels;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryQuantityDirection;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Service
public class InventoryOperationPostingService {

    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final DbInventoryOperationRepository repository;
    private final InventoryOperationService operationService;
    private final AuthorizationService authorizationService;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalObjectMapper;

    public InventoryOperationPostingService(DbInventoryOperationRepository repository,
                                            InventoryOperationService operationService,
                                            AuthorizationService authorizationService,
                                            ObjectMapper objectMapper) {
        this.repository = repository;
        this.operationService = operationService;
        this.authorizationService = authorizationService;
        this.objectMapper = objectMapper;
        this.canonicalObjectMapper = objectMapper.copy()
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    @Transactional
    public InventoryOperationService.CommandResult complete(
            String actorName,
            int companyId,
            int branchId,
            long documentId,
            InventoryOperationModels.CompleteRequest request) {
        validateScopeAndCompleteRequest(companyId, branchId, documentId, request);
        String actor = normalizeActor(actorName);
        String key = request.idempotencyKey().trim();
        String requestHash = hash(canonicalComplete(documentId, request));
        DbInventoryOperationRepository.CommandRecord command = claimCommand(
                companyId, branchId, documentId, "COMPLETE", key, requestHash, actor);
        InventoryOperationModels.DetailResponse replay = replay(command, requestHash);
        if (replay != null) {
            return new InventoryOperationService.CommandResult(
                    operationService.presentReplay(actor, replay), true);
        }

        DbInventoryOperationRepository.PostingHeader header =
                lockHeader(companyId, branchId, documentId);
        requireVersion(header.version(), request.expectedVersion());
        if (header.status() != InventoryDocumentStatus.IN_PROGRESS) {
            throw statusConflict("COMPLETE", header.status());
        }

        List<DbInventoryOperationRepository.PostingLine> lines =
                repository.findPostingLinesForUpdate(companyId, documentId);
        if (lines.isEmpty()) {
            throw conflict("INVENTORY_OPERATION_LINES_REQUIRED",
                    "Inventory operation has no lines to complete");
        }
        validateIntegralDocumentLines(lines);
        Map<Long, BigDecimal> requestedProcessing = completionQuantities(request.lines(), lines);
        List<CompletionLineState> completionLines = completionLineStates(lines, requestedProcessing);
        if (completionLines.stream().noneMatch(line -> line.delta().signum() > 0)) {
            throw badRequest("INVENTORY_COMPLETION_QUANTITY_REQUIRED",
                    "At least one completion quantity must be greater than zero");
        }
        boolean partial = completionLines.stream()
                .anyMatch(line -> line.newProcessed().compareTo(line.source().requestedQuantity()) < 0);
        if (partial && !request.createBackorder()) {
            throw conflict("INVENTORY_PARTIAL_REQUIRES_BACKORDER",
                    "Partial completion requires createBackorder=true");
        }

        Map<Long, DbInventoryOperationRepository.ProductLock> products =
                lockAndValidateProducts(companyId, completionLines.stream()
                        .map(line -> line.source().productId())
                        .collect(java.util.stream.Collectors.toSet()));
        List<PostingLeg> legs = completionLegs(header, completionLines, products);
        validateDestinationEligibility(companyId, legs, products);
        List<PostedLeg> postedLegs = postLegs(
                companyId, documentId, actor, "COMPLETE", legs);

        for (CompletionLineState line : completionLines) {
            BigDecimal unitCost = serverUnitCost(products.get(line.source().productId()));
            if (repository.updateProcessedLine(
                    companyId,
                    documentId,
                    line.source().documentLineId(),
                    line.newProcessed(),
                    unitCost,
                    line.source().version()) != 1) {
                throw versionConflict();
            }
        }

        Long backorderDocumentId = partial
                ? createBackorder(header, completionLines, products, actor)
                : null;
        ObjectNode snapshot = completionSnapshot(
                header, completionLines, postedLegs, actor, backorderDocumentId, null);
        if (repository.markCompleted(
                companyId, branchId, documentId, header.version(), snapshot, actor) != 1) {
            throw versionConflict();
        }
        repository.insertFinanceOutbox(
                companyId,
                branchId,
                documentId,
                "INVENTORY_DOCUMENT_COMPLETED",
                "inventory-document:" + documentId + ":completed",
                snapshot);
        repository.insertActivity(
                companyId,
                documentId,
                "COMPLETED",
                InventoryDocumentStatus.IN_PROGRESS,
                InventoryDocumentStatus.COMPLETED,
                actor,
                null,
                objectMapper.valueToTree(Map.of(
                        "movementCount", postedLegs.size(),
                        "backorderDocumentId", backorderDocumentId == null
                                ? objectMapper.nullNode() : backorderDocumentId)));

        InventoryOperationModels.DetailResponse response =
                operationService.detail(actor, companyId, branchId, documentId);
        completeCommand(companyId, command.commandId(), documentId, response);
        return new InventoryOperationService.CommandResult(response, false);
    }

    @Transactional
    public InventoryOperationService.CommandResult reverse(
            String actorName,
            int companyId,
            int branchId,
            long documentId,
            InventoryOperationModels.TransitionRequest request) {
        validateScopeAndTransition(companyId, branchId, documentId, request);
        String actor = normalizeActor(actorName);
        String key = request.idempotencyKey().trim();
        String requestHash = hash(new CanonicalReverse(
                documentId, request.expectedVersion(), blankToNull(request.reason())));
        DbInventoryOperationRepository.CommandRecord command = claimCommand(
                companyId, branchId, documentId, "REVERSE", key, requestHash, actor);
        InventoryOperationModels.DetailResponse replay = replay(command, requestHash);
        if (replay != null) {
            return new InventoryOperationService.CommandResult(
                    operationService.presentReplay(actor, replay), true);
        }

        DbInventoryOperationRepository.PostingHeader original =
                lockHeader(companyId, branchId, documentId);
        requireVersion(original.version(), request.expectedVersion());
        if (original.status() != InventoryDocumentStatus.COMPLETED) {
            throw statusConflict("REVERSE", original.status());
        }
        if (original.reversalOfDocumentId() != null) {
            throw conflict("INVENTORY_REVERSAL_OF_REVERSAL_FORBIDDEN",
                    "A reversal document cannot itself be reversed");
        }
        if (original.completionSnapshot() == null
                || !original.completionSnapshot().isObject()) {
            throw conflict("INVENTORY_COMPLETION_SNAPSHOT_INVALID",
                    "Completed inventory operation has no valid immutable snapshot");
        }
        if (repository.findSummary(companyId, branchId, documentId)
                .map(InventoryOperationModels.SummaryResponse::reversalDocumentId)
                .orElse(null) != null) {
            throw conflict("INVENTORY_REVERSAL_ALREADY_EXISTS",
                    "Inventory operation already has a linked reversal");
        }

        List<DbInventoryOperationRepository.PostingLine> originalLines =
                repository.findPostingLinesForUpdate(companyId, documentId);
        Map<Long, DbInventoryOperationRepository.PostingLine> sourceLineById =
                originalLines.stream().collect(java.util.stream.Collectors.toMap(
                        DbInventoryOperationRepository.PostingLine::documentLineId,
                        line -> line));
        List<SnapshotLine> snapshotLines =
                parseSnapshot(original.completionSnapshot(), sourceLineById);
        Set<Long> productIds = snapshotLines.stream()
                .map(SnapshotLine::productId)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, DbInventoryOperationRepository.ProductLock> products =
                lockAndValidateProducts(companyId, productIds);

        LocalDate reversalDate = LocalDate.now();
        String reversalNumber = repository.nextDocumentNumber(
                companyId, branchId, original.documentType(), reversalDate);
        long reversalDocumentId = repository.insertLinkedDocument(
                companyId,
                branchId,
                reversalNumber,
                original,
                original.sourceBranchId(),
                original.destinationBranchId(),
                reversalDate,
                null,
                original.documentId(),
                reversalNotes(original, request.reason()),
                actor);
        if (reversalDocumentId <= 0) {
            throw conflict("INVENTORY_REVERSAL_CREATE_CONFLICT",
                    "Linked reversal document could not be created");
        }

        Map<Long, Long> reversalLineIds = new HashMap<>();
        int lineNumber = 1;
        for (SnapshotLine snapshotLine : snapshotLines) {
            DbInventoryOperationRepository.PostingLine source =
                    sourceLineById.get(snapshotLine.documentLineId());
            InventoryQuantityDirection direction =
                    original.documentType() == InventoryDocumentType.INTERNAL_TRANSFER
                            ? InventoryQuantityDirection.OUT
                            : opposite(source.direction());
            long reversalLineId = repository.insertLinkedLine(
                    companyId,
                    reversalDocumentId,
                    lineNumber++,
                    source,
                    direction,
                    snapshotLine.processedQuantity(),
                    snapshotLine.unitCost(),
                    objectMapper.valueToTree(Map.of(
                            "reversalOfDocumentLineId", source.documentLineId())));
            if (reversalLineId <= 0) {
                throw conflict("INVENTORY_REVERSAL_LINE_CREATE_CONFLICT",
                        "Linked reversal line could not be created");
            }
            reversalLineIds.put(source.documentLineId(), reversalLineId);
        }

        if (repository.transition(
                companyId, branchId, reversalDocumentId,
                InventoryDocumentStatus.DRAFT, InventoryDocumentStatus.APPROVED,
                0L, "SUBMIT", actor, request.reason()) != 1
            || repository.transition(
                companyId, branchId, reversalDocumentId,
                InventoryDocumentStatus.APPROVED, InventoryDocumentStatus.IN_PROGRESS,
                1L, "START", actor, request.reason()) != 1) {
            throw versionConflict();
        }

        List<PostingLeg> inverseLegs = inverseLegs(snapshotLines, reversalLineIds);
        validateDestinationEligibility(companyId, inverseLegs, products);
        List<PostedLeg> postedLegs = postLegs(
                companyId, reversalDocumentId, actor, "REVERSE", inverseLegs);
        for (SnapshotLine snapshotLine : snapshotLines) {
            long reversalLineId = reversalLineIds.get(snapshotLine.documentLineId());
            if (repository.updateProcessedLine(
                    companyId,
                    reversalDocumentId,
                    reversalLineId,
                    snapshotLine.processedQuantity(),
                    snapshotLine.unitCost(),
                    0L) != 1) {
                throw versionConflict();
            }
        }

        DbInventoryOperationRepository.PostingHeader reversalHeader =
                new DbInventoryOperationRepository.PostingHeader(
                        reversalDocumentId,
                        reversalNumber,
                        original.documentType(),
                        InventoryDocumentStatus.IN_PROGRESS,
                        original.approvalRequired(),
                        companyId,
                        branchId,
                        original.sourceBranchId(),
                        original.destinationBranchId(),
                        LocalDate.now(),
                        original.partyType(),
                        original.partyId(),
                        original.currencyCode(),
                        reversalNotes(original, request.reason()),
                        objectMapper.createObjectNode(),
                        null,
                        original.documentId(),
                        2L);
        List<CompletionLineState> reversalCompletionLines = new ArrayList<>();
        for (SnapshotLine snapshotLine : snapshotLines) {
            DbInventoryOperationRepository.PostingLine source =
                    sourceLineById.get(snapshotLine.documentLineId());
            reversalCompletionLines.add(new CompletionLineState(
                    new DbInventoryOperationRepository.PostingLine(
                            reversalLineIds.get(snapshotLine.documentLineId()),
                            source.lineNumber(),
                            source.productId(),
                            original.documentType() == InventoryDocumentType.INTERNAL_TRANSFER
                                    ? InventoryQuantityDirection.OUT
                                    : opposite(source.direction()),
                            snapshotLine.processedQuantity(),
                            ZERO,
                            source.uomCode(),
                            snapshotLine.unitCost(),
                            source.reasonCode(),
                            source.documentLineId(),
                            objectMapper.createObjectNode(),
                            0L),
                    snapshotLine.processedQuantity(),
                    snapshotLine.processedQuantity()));
        }
        ObjectNode reversalSnapshot = completionSnapshot(
                reversalHeader,
                reversalCompletionLines,
                postedLegs,
                actor,
                null,
                original.documentId());
        if (repository.markCompleted(
                companyId, branchId, reversalDocumentId, 2L,
                reversalSnapshot, actor) != 1) {
            throw versionConflict();
        }
        repository.insertFinanceOutbox(
                companyId,
                branchId,
                reversalDocumentId,
                "INVENTORY_DOCUMENT_REVERSED",
                "inventory-document:" + reversalDocumentId + ":completed-reversal",
                reversalSnapshot);
        repository.insertActivity(
                companyId,
                reversalDocumentId,
                "COMPLETED_REVERSAL",
                InventoryDocumentStatus.IN_PROGRESS,
                InventoryDocumentStatus.COMPLETED,
                actor,
                request.reason(),
                objectMapper.valueToTree(Map.of(
                        "reversalOfDocumentId", original.documentId(),
                        "movementCount", postedLegs.size())));

        if (repository.markReversed(
                companyId, branchId, original.documentId(),
                original.version(), actor) != 1) {
            throw versionConflict();
        }
        repository.insertActivity(
                companyId,
                original.documentId(),
                "REVERSED",
                InventoryDocumentStatus.COMPLETED,
                InventoryDocumentStatus.REVERSED,
                actor,
                request.reason(),
                objectMapper.valueToTree(Map.of(
                        "reversalDocumentId", reversalDocumentId)));

        InventoryOperationModels.DetailResponse response =
                operationService.detail(actor, companyId, branchId, original.documentId());
        completeCommand(companyId, command.commandId(), original.documentId(), response);
        return new InventoryOperationService.CommandResult(response, false);
    }

    private DbInventoryOperationRepository.CommandRecord claimCommand(
            int companyId,
            int branchId,
            long documentId,
            String commandType,
            String key,
            String requestHash,
            String actor) {
        repository.claimCommand(
                companyId, branchId, documentId, commandType, key, requestHash, actor);
        return repository.findCommandForUpdate(companyId, branchId, commandType, key)
                .orElseThrow(() -> internal(
                        "INVENTORY_OPERATION_COMMAND_MISSING",
                        "Inventory operation command state could not be locked"));
    }

    private DbInventoryOperationRepository.PostingHeader lockHeader(
            int companyId, int branchId, long documentId) {
        return repository.findPostingHeaderForUpdate(companyId, branchId, documentId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "INVENTORY_OPERATION_NOT_FOUND",
                        "Inventory operation was not found in the selected branch"));
    }

    private Map<Long, DbInventoryOperationRepository.ProductLock> lockAndValidateProducts(
            int companyId, Set<Long> productIds) {
        Set<Long> orderedIds = new TreeSet<>(productIds);
        List<DbInventoryOperationRepository.ProductLock> locks =
                repository.lockProducts(companyId, orderedIds);
        if (locks.size() != orderedIds.size()) {
            throw conflict("INVENTORY_PRODUCT_NOT_FOUND",
                    "One or more inventory products no longer exist");
        }
        Map<Long, DbInventoryOperationRepository.ProductLock> products =
                new LinkedHashMap<>();
        for (DbInventoryOperationRepository.ProductLock product : locks) {
            String tracking = product.trackingType() == null
                    ? "QUANTITY" : product.trackingType().toUpperCase();
            if (Set.of("SERIAL", "IMEI").contains(tracking)) {
                throw unprocessable(
                        "INVENTORY_SERIALIZED_ADAPTER_REQUIRED",
                        "Serialized and IMEI products require the identifier-aware completion adapter");
            }
            if ("BATCH".equals(tracking)) {
                throw unprocessable(
                        "INVENTORY_BATCH_ADAPTER_REQUIRED",
                        "Batch-tracked products require the batch-aware completion adapter");
            }
            if (!product.trackInventory()) {
                throw unprocessable(
                        "INVENTORY_PRODUCT_NOT_STOCK_TRACKED",
                        "Non-stock products cannot be posted through inventory documents");
            }
            products.put(product.productId(), product);
        }
        return products;
    }

    private void validateDestinationEligibility(
            int companyId,
            List<PostingLeg> legs,
            Map<Long, DbInventoryOperationRepository.ProductLock> products) {
        Set<Integer> inboundBranches = legs.stream()
                .filter(leg -> leg.delta().signum() > 0)
                .map(PostingLeg::branchId)
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        Set<Long> inboundProducts = legs.stream()
                .filter(leg -> leg.delta().signum() > 0)
                .map(PostingLeg::productId)
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        if (inboundBranches.isEmpty()) {
            return;
        }
        Set<BranchProductKey> eligible = new HashSet<>();
        for (DbInventoryOperationRepository.BranchEligibility row :
                repository.lockBranchEligibility(companyId, inboundBranches, inboundProducts)) {
            if (row.active()) {
                eligible.add(new BranchProductKey(row.branchId(), row.productId()));
            }
        }
        for (PostingLeg leg : legs) {
            if (leg.delta().signum() <= 0) {
                continue;
            }
            DbInventoryOperationRepository.ProductLock product = products.get(leg.productId());
            if (!"ACTIVE".equalsIgnoreCase(product.lifecycleStatus())
                    || !eligible.contains(new BranchProductKey(leg.branchId(), leg.productId()))) {
                throw conflict(
                        "INVENTORY_DESTINATION_NOT_ELIGIBLE",
                        "Product " + leg.productId()
                                + " is not active in destination branch " + leg.branchId());
            }
        }
    }

    private List<PostedLeg> postLegs(int companyId,
                                     long documentId,
                                     String actor,
                                     String operation,
                                     List<PostingLeg> legs) {
        List<BalanceKey> balanceKeys = legs.stream()
                .map(leg -> new BalanceKey(leg.branchId(), leg.productId()))
                .distinct()
                .sorted(Comparator.comparingInt(BalanceKey::branchId)
                        .thenComparingLong(BalanceKey::productId))
                .toList();
        Map<BalanceKey, BalanceState> balances = new LinkedHashMap<>();
        for (BalanceKey key : balanceKeys) {
            repository.ensureBalance(companyId, key.branchId(), key.productId());
        }
        for (BalanceKey key : balanceKeys) {
            DbInventoryOperationRepository.BalanceLock locked =
                    repository.lockBalance(companyId, key.branchId(), key.productId())
                            .orElseThrow(() -> conflict(
                                    "INVENTORY_BALANCE_NOT_FOUND",
                                    "Inventory balance could not be locked"));
            balances.put(key, new BalanceState(
                    locked.quantity(), locked.reservedQuantity(), locked.version()));
        }

        List<PostingLeg> orderedLegs = legs.stream()
                .sorted(Comparator.comparingInt(PostingLeg::lineNumber)
                        .thenComparingInt(PostingLeg::branchId)
                        .thenComparingLong(PostingLeg::documentLineId))
                .toList();
        List<PostedLeg> posted = new ArrayList<>();
        int sequence = 0;
        for (PostingLeg leg : orderedLegs) {
            BalanceKey balanceKey = new BalanceKey(leg.branchId(), leg.productId());
            BalanceState state = balances.get(balanceKey);
            BigDecimal after = state.quantity().add(leg.delta());
            if (leg.delta().signum() < 0
                    && after.compareTo(state.reservedQuantity()) < 0) {
                throw conflict(
                        "INVENTORY_SOURCE_AVAILABILITY_INSUFFICIENT",
                        "Available stock is insufficient for product " + leg.productId()
                                + " in branch " + leg.branchId());
            }
            if (repository.updateBalance(
                    companyId,
                    leg.branchId(),
                    leg.productId(),
                    leg.delta(),
                    state.version()) != 1) {
                throw conflict(
                        "INVENTORY_BALANCE_VERSION_CONFLICT",
                        "Inventory balance changed; retry completion");
            }
            String idempotencyBase = "inventory-document:" + documentId
                    + ":" + operation.toLowerCase()
                    + ":line:" + leg.documentLineId()
                    + ":branch:" + leg.branchId()
                    + ":seq:" + sequence++;
            long ledgerId = repository.insertPostingLedger(
                    companyId,
                    leg.branchId(),
                    leg.productId(),
                    leg.delta(),
                    leg.movementType(),
                    documentId,
                    leg.documentLineId(),
                    actor,
                    operation + " " + documentId,
                    idempotencyBase + ":ledger");
            long movementId = repository.insertPostingMovement(
                    companyId,
                    leg.branchId(),
                    leg.productId(),
                    leg.delta(),
                    leg.movementType(),
                    leg.fromBranchId(),
                    leg.toBranchId(),
                    documentId,
                    leg.documentLineId(),
                    actor,
                    operation + " " + documentId,
                    idempotencyBase + ":movement");
            if (ledgerId <= 0 || movementId <= 0) {
                throw conflict(
                        "INVENTORY_POSTING_IDEMPOTENCY_CONFLICT",
                        "Inventory posting already exists for this document line");
            }
            posted.add(new PostedLeg(
                    leg,
                    state.quantity(),
                    after,
                    state.version() + 1,
                    ledgerId,
                    movementId));
            balances.put(balanceKey, new BalanceState(
                    after, state.reservedQuantity(), state.version() + 1));
        }
        return posted;
    }

    private List<PostingLeg> completionLegs(
            DbInventoryOperationRepository.PostingHeader header,
            List<CompletionLineState> lines,
            Map<Long, DbInventoryOperationRepository.ProductLock> products) {
        List<PostingLeg> legs = new ArrayList<>();
        for (CompletionLineState line : lines) {
            if (line.delta().signum() == 0) {
                continue;
            }
            if (header.documentType() == InventoryDocumentType.INTERNAL_TRANSFER) {
                legs.add(new PostingLeg(
                        line.source().documentLineId(),
                        line.source().lineNumber(),
                        line.source().productId(),
                        header.sourceBranchId(),
                        line.delta().negate(),
                        "TRANSFER_OUT",
                        header.sourceBranchId(),
                        header.destinationBranchId(),
                        serverUnitCost(products.get(line.source().productId()))));
                legs.add(new PostingLeg(
                        line.source().documentLineId(),
                        line.source().lineNumber(),
                        line.source().productId(),
                        header.destinationBranchId(),
                        line.delta(),
                        "TRANSFER_IN",
                        header.sourceBranchId(),
                        header.destinationBranchId(),
                        serverUnitCost(products.get(line.source().productId()))));
            } else {
                BigDecimal signed = line.source().direction() == InventoryQuantityDirection.IN
                        ? line.delta() : line.delta().negate();
                legs.add(new PostingLeg(
                        line.source().documentLineId(),
                        line.source().lineNumber(),
                        line.source().productId(),
                        header.branchId(),
                        signed,
                        movementType(header.documentType(), line.source().direction()),
                        signed.signum() < 0 ? header.branchId() : null,
                        signed.signum() > 0 ? header.branchId() : null,
                        serverUnitCost(products.get(line.source().productId()))));
            }
        }
        return legs;
    }

    private List<PostingLeg> inverseLegs(
            List<SnapshotLine> snapshotLines,
            Map<Long, Long> reversalLineIds) {
        List<PostingLeg> legs = new ArrayList<>();
        for (SnapshotLine line : snapshotLines) {
            int lineNumber = line.lineNumber();
            long reversalLineId = reversalLineIds.get(line.documentLineId());
            for (SnapshotPosting posting : line.postings()) {
                BigDecimal delta = posting.quantityDelta().negate();
                String type = switch (posting.movementType()) {
                    case "TRANSFER_OUT" -> "TRANSFER_IN";
                    case "TRANSFER_IN" -> "TRANSFER_OUT";
                    default -> "ADJUSTMENT";
                };
                legs.add(new PostingLeg(
                        reversalLineId,
                        lineNumber,
                        line.productId(),
                        posting.branchId(),
                        delta,
                        type,
                        posting.toBranchId(),
                        posting.fromBranchId(),
                        line.unitCost()));
            }
        }
        return legs;
    }

    private Long createBackorder(
            DbInventoryOperationRepository.PostingHeader header,
            List<CompletionLineState> completionLines,
            Map<Long, DbInventoryOperationRepository.ProductLock> products,
            String actor) {
        LocalDate backorderDate = LocalDate.now();
        String number = repository.nextDocumentNumber(
                header.companyId(), header.branchId(), header.documentType(), backorderDate);
        long backorderId = repository.insertLinkedDocument(
                header.companyId(),
                header.branchId(),
                number,
                header,
                header.sourceBranchId(),
                header.destinationBranchId(),
                backorderDate,
                header.documentId(),
                null,
                "Backorder for " + header.documentNumber(),
                actor);
        if (backorderId <= 0) {
            throw conflict("INVENTORY_BACKORDER_CREATE_CONFLICT",
                    "Backorder could not be created");
        }
        int lineNumber = 1;
        for (CompletionLineState line : completionLines) {
            BigDecimal remainder = line.source().requestedQuantity()
                    .subtract(line.newProcessed());
            if (remainder.signum() <= 0) {
                continue;
            }
            if (repository.insertLinkedLine(
                    header.companyId(),
                    backorderId,
                    lineNumber++,
                    line.source(),
                    line.source().direction(),
                    remainder,
                    serverUnitCost(products.get(line.source().productId())),
                    line.source().metadata()) <= 0) {
                throw conflict("INVENTORY_BACKORDER_LINE_CREATE_CONFLICT",
                        "Backorder line could not be created");
            }
        }
        repository.insertActivity(
                header.companyId(),
                backorderId,
                "BACKORDER_CREATED",
                null,
                InventoryDocumentStatus.DRAFT,
                actor,
                null,
                objectMapper.valueToTree(Map.of(
                        "backorderOfDocumentId", header.documentId())));
        return backorderId;
    }

    private ObjectNode completionSnapshot(
            DbInventoryOperationRepository.PostingHeader header,
            List<CompletionLineState> lines,
            List<PostedLeg> postedLegs,
            String actor,
            Long backorderDocumentId,
            Long reversalOfDocumentId) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", 1);
        root.put("documentId", header.documentId());
        root.put("documentNumber", header.documentNumber());
        root.put("documentType", header.documentType().name());
        root.put("completedBy", actor);
        if (backorderDocumentId == null) root.putNull("backorderDocumentId");
        else root.put("backorderDocumentId", backorderDocumentId);
        if (reversalOfDocumentId == null) root.putNull("reversalOfDocumentId");
        else root.put("reversalOfDocumentId", reversalOfDocumentId);
        ArrayNode lineNodes = root.putArray("lines");
        Map<Long, List<PostedLeg>> postingsByLine = postedLegs.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        posted -> posted.leg().documentLineId(),
                        LinkedHashMap::new,
                        java.util.stream.Collectors.toList()));
        for (CompletionLineState line : lines) {
            ObjectNode lineNode = lineNodes.addObject();
            lineNode.put("documentLineId", line.source().documentLineId());
            lineNode.put("lineNumber", line.source().lineNumber());
            lineNode.put("productId", line.source().productId());
            lineNode.put("direction", line.source().direction().name());
            lineNode.put("requestedQuantity", line.source().requestedQuantity());
            lineNode.put("processedQuantity", line.newProcessed());
            BigDecimal unitCost = line.source().unitCost() == null
                    ? postedLegs.stream()
                    .filter(posted -> posted.leg().documentLineId()
                            == line.source().documentLineId())
                    .map(posted -> posted.leg().unitCost())
                    .findFirst().orElse(ZERO)
                    : line.source().unitCost();
            lineNode.put("unitCost", unitCost);
            ArrayNode postings = lineNode.putArray("postings");
            for (PostedLeg posted : postingsByLine.getOrDefault(
                    line.source().documentLineId(), List.of())) {
                ObjectNode posting = postings.addObject();
                posting.put("branchId", posted.leg().branchId());
                posting.put("quantityDelta", posted.leg().delta());
                posting.put("movementType", posted.leg().movementType());
                if (posted.leg().fromBranchId() == null) posting.putNull("fromBranchId");
                else posting.put("fromBranchId", posted.leg().fromBranchId());
                if (posted.leg().toBranchId() == null) posting.putNull("toBranchId");
                else posting.put("toBranchId", posted.leg().toBranchId());
                posting.put("balanceBefore", posted.balanceBefore());
                posting.put("balanceAfter", posted.balanceAfter());
                posting.put("balanceVersionAfter", posted.balanceVersionAfter());
                posting.put("ledgerId", posted.ledgerId());
                posting.put("movementId", posted.movementId());
            }
        }
        return root;
    }

    private List<SnapshotLine> parseSnapshot(
            JsonNode snapshot,
            Map<Long, DbInventoryOperationRepository.PostingLine> sourceLines) {
        JsonNode lineNodes = snapshot.path("lines");
        if (!lineNodes.isArray() || lineNodes.isEmpty()) {
            throw conflict("INVENTORY_COMPLETION_SNAPSHOT_INVALID",
                    "Completion snapshot does not contain posted lines");
        }
        List<SnapshotLine> result = new ArrayList<>();
        for (JsonNode line : lineNodes) {
            long lineId = requiredLong(line, "documentLineId");
            long productId = requiredLong(line, "productId");
            BigDecimal processed = requiredDecimal(line, "processedQuantity");
            BigDecimal cost = requiredDecimal(line, "unitCost");
            DbInventoryOperationRepository.PostingLine source = sourceLines.get(lineId);
            if (source == null || source.productId() != productId
                    || processed.signum() <= 0 || !isIntegral(processed)) {
                throw conflict("INVENTORY_COMPLETION_SNAPSHOT_INVALID",
                        "Completion snapshot line does not match immutable document data");
            }
            JsonNode postingNodes = line.path("postings");
            if (!postingNodes.isArray() || postingNodes.isEmpty()) {
                throw conflict("INVENTORY_COMPLETION_SNAPSHOT_INVALID",
                        "Completion snapshot line has no postings");
            }
            List<SnapshotPosting> postings = new ArrayList<>();
            for (JsonNode posting : postingNodes) {
                postings.add(new SnapshotPosting(
                        Math.toIntExact(requiredLong(posting, "branchId")),
                        requiredDecimal(posting, "quantityDelta"),
                        posting.path("movementType").asText(),
                        nullableInteger(posting, "fromBranchId"),
                        nullableInteger(posting, "toBranchId")));
            }
            result.add(new SnapshotLine(
                    lineId, source.lineNumber(), productId, processed, cost, postings));
        }
        return result;
    }

    private Map<Long, BigDecimal> completionQuantities(
            List<InventoryOperationModels.CompletionLineRequest> requests,
            List<DbInventoryOperationRepository.PostingLine> lines) {
        Set<Long> validLineIds = lines.stream()
                .map(DbInventoryOperationRepository.PostingLine::documentLineId)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, BigDecimal> result = new HashMap<>();
        for (InventoryOperationModels.CompletionLineRequest request : requests) {
            if (!validLineIds.contains(request.documentLineId())) {
                throw badRequest("INVENTORY_COMPLETION_LINE_INVALID",
                        "Completion references a line outside the selected document");
            }
            if (result.put(request.documentLineId(), request.quantity()) != null) {
                throw badRequest("INVENTORY_COMPLETION_LINE_DUPLICATE",
                        "Completion line quantities must be unique");
            }
        }
        return result;
    }

    private List<CompletionLineState> completionLineStates(
            List<DbInventoryOperationRepository.PostingLine> lines,
            Map<Long, BigDecimal> requestedProcessing) {
        List<CompletionLineState> result = new ArrayList<>();
        for (DbInventoryOperationRepository.PostingLine line : lines) {
            BigDecimal delta = requestedProcessing.getOrDefault(
                    line.documentLineId(), ZERO);
            BigDecimal newProcessed = line.processedQuantity().add(delta);
            if (delta.signum() < 0
                    || newProcessed.compareTo(line.requestedQuantity()) > 0) {
                throw conflict("INVENTORY_OVER_PROCESSING_FORBIDDEN",
                        "Completion quantity exceeds remaining quantity for line "
                                + line.documentLineId());
            }
            result.add(new CompletionLineState(line, delta, newProcessed));
        }
        return result;
    }

    private void validateIntegralDocumentLines(
            List<DbInventoryOperationRepository.PostingLine> lines) {
        for (DbInventoryOperationRepository.PostingLine line : lines) {
            if (!isIntegral(line.requestedQuantity())
                    || !isIntegral(line.processedQuantity())) {
                throw unprocessable(
                        "INVENTORY_QUANTITY_FRACTION_UNSUPPORTED",
                        "Fractional inventory quantities are not supported until decimal-safe legacy readers are migrated");
            }
        }
    }

    private void validateScopeAndCompleteRequest(
            int companyId,
            int branchId,
            long documentId,
            InventoryOperationModels.CompleteRequest request) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        TenantSqlIdentifiers.requirePositive(documentId, "documentId");
        if (request == null || request.expectedVersion() == null
                || request.expectedVersion() < 0) {
            throw badRequest("EXPECTED_VERSION_INVALID",
                    "expectedVersion must be zero or greater");
        }
        if (request.idempotencyKey() == null || request.idempotencyKey().isBlank()) {
            throw badRequest("IDEMPOTENCY_KEY_REQUIRED", "idempotencyKey is required");
        }
        if (request.lines() == null || request.lines().isEmpty()) {
            throw badRequest("INVENTORY_COMPLETION_LINES_REQUIRED",
                    "At least one completion line quantity is required");
        }
        for (InventoryOperationModels.CompletionLineRequest line : request.lines()) {
            if (line.quantity() == null || line.quantity().signum() < 0) {
                throw badRequest("INVENTORY_COMPLETION_QUANTITY_INVALID",
                        "Completion quantities must be zero or greater");
            }
            if (!isIntegral(line.quantity())) {
                throw unprocessable(
                        "INVENTORY_QUANTITY_FRACTION_UNSUPPORTED",
                        "Fractional inventory quantities are not supported until decimal-safe legacy readers are migrated");
            }
        }
    }

    private void validateScopeAndTransition(
            int companyId,
            int branchId,
            long documentId,
            InventoryOperationModels.TransitionRequest request) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        TenantSqlIdentifiers.requirePositive(documentId, "documentId");
        if (request == null || request.expectedVersion() == null
                || request.expectedVersion() < 0) {
            throw badRequest("EXPECTED_VERSION_INVALID",
                    "expectedVersion must be zero or greater");
        }
        if (request.idempotencyKey() == null || request.idempotencyKey().isBlank()) {
            throw badRequest("IDEMPOTENCY_KEY_REQUIRED", "idempotencyKey is required");
        }
    }

    private CanonicalComplete canonicalComplete(
            long documentId,
            InventoryOperationModels.CompleteRequest request) {
        List<CanonicalCompleteLine> lines = request.lines().stream()
                .map(line -> new CanonicalCompleteLine(
                        line.documentLineId(),
                        canonicalDecimal(line.quantity())))
                .sorted(Comparator.comparingLong(CanonicalCompleteLine::documentLineId))
                .toList();
        return new CanonicalComplete(
                documentId, request.expectedVersion(), request.createBackorder(), lines);
    }

    private InventoryOperationModels.DetailResponse replay(
            DbInventoryOperationRepository.CommandRecord command,
            String requestHash) {
        if (!requestHash.equals(command.requestHash())) {
            throw conflict(
                    "IDEMPOTENCY_KEY_PAYLOAD_CONFLICT",
                    "The same idempotency key was already used with a different inventory operation payload");
        }
        if (!"COMPLETED".equalsIgnoreCase(command.status())
                || command.responsePayload() == null) {
            return null;
        }
        try {
            return objectMapper.treeToValue(
                    command.responsePayload(),
                    InventoryOperationModels.DetailResponse.class);
        } catch (Exception exception) {
            throw internal(
                    "INVENTORY_OPERATION_REPLAY_INVALID",
                    "Stored inventory operation response could not be replayed");
        }
    }

    private void completeCommand(int companyId,
                                 long commandId,
                                 long documentId,
                                 InventoryOperationModels.DetailResponse response) {
        if (repository.completeCommand(
                companyId,
                commandId,
                documentId,
                objectMapper.valueToTree(response)) != 1) {
            throw internal(
                    "INVENTORY_OPERATION_COMMAND_COMPLETE_FAILED",
                    "Inventory operation response could not be persisted for replay");
        }
    }

    private String movementType(InventoryDocumentType type,
                                InventoryQuantityDirection direction) {
        return switch (type) {
            case RECEIPT -> "STOCK_IN";
            case DELIVERY -> "SALE";
            case CUSTOMER_RETURN, SUPPLIER_RETURN -> "RETURN";
            case DAMAGE_SCRAP -> "DAMAGE";
            case ADJUSTMENT, COUNT_ADJUSTMENT -> "ADJUSTMENT";
            case INTERNAL_TRANSFER -> direction == InventoryQuantityDirection.IN
                    ? "TRANSFER_IN" : "TRANSFER_OUT";
        };
    }

    private BigDecimal serverUnitCost(
            DbInventoryOperationRepository.ProductLock product) {
        return product.buyingPrice() == null
                ? ZERO : product.buyingPrice().max(ZERO);
    }

    private InventoryQuantityDirection opposite(InventoryQuantityDirection direction) {
        return direction == InventoryQuantityDirection.IN
                ? InventoryQuantityDirection.OUT : InventoryQuantityDirection.IN;
    }

    private String reversalNotes(
            DbInventoryOperationRepository.PostingHeader original,
            String reason) {
        String suffix = blankToNull(reason);
        String value = "Reversal of " + original.documentNumber()
                + (suffix == null ? "" : ": " + suffix);
        return value.length() <= 2_000 ? value : value.substring(0, 2_000);
    }

    private long requiredLong(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.canConvertToLong()) {
            throw conflict("INVENTORY_COMPLETION_SNAPSHOT_INVALID",
                    "Completion snapshot field is invalid: " + field);
        }
        return value.longValue();
    }

    private BigDecimal requiredDecimal(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isNumber()) {
            throw conflict("INVENTORY_COMPLETION_SNAPSHOT_INVALID",
                    "Completion snapshot field is invalid: " + field);
        }
        return value.decimalValue();
    }

    private Integer nullableInteger(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.intValue();
    }

    private void requireVersion(long current, long requested) {
        if (current != requested) {
            throw versionConflict();
        }
    }

    private boolean isIntegral(BigDecimal value) {
        return value != null && value.stripTrailingZeros().scale() <= 0;
    }

    private BigDecimal canonicalDecimal(BigDecimal value) {
        if (value == null || value.signum() == 0) return ZERO;
        return value.stripTrailingZeros();
    }

    private String hash(Object value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    canonicalObjectMapper.writeValueAsString(value)
                            .getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte item : digest) result.append(String.format("%02x", item));
            return result.toString();
        } catch (Exception exception) {
            throw badRequest("REQUEST_HASH_FAILED",
                    "Inventory operation request could not be hashed");
        }
    }

    private String normalizeActor(String actorName) {
        if (actorName == null || actorName.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACTOR_REQUIRED",
                    "Authenticated actor is required");
        }
        String actor = actorName.trim();
        return actor.length() <= 120 ? actor : actor.substring(0, 120);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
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

    private ApiException versionConflict() {
        return conflict(
                "INVENTORY_OPERATION_VERSION_CONFLICT",
                "Inventory operation changed; reload and retry with the current version");
    }

    private ApiException statusConflict(String command, InventoryDocumentStatus status) {
        return conflict(
                "INVENTORY_OPERATION_STATUS_CONFLICT",
                command + " is not allowed while the inventory operation is " + status.name());
    }

    private record CompletionLineState(
            DbInventoryOperationRepository.PostingLine source,
            BigDecimal delta,
            BigDecimal newProcessed) {
    }

    private record PostingLeg(long documentLineId,
                              int lineNumber,
                              long productId,
                              int branchId,
                              BigDecimal delta,
                              String movementType,
                              Integer fromBranchId,
                              Integer toBranchId,
                              BigDecimal unitCost) {
    }

    private record PostedLeg(PostingLeg leg,
                             BigDecimal balanceBefore,
                             BigDecimal balanceAfter,
                             long balanceVersionAfter,
                             long ledgerId,
                             long movementId) {
    }

    private record BalanceKey(int branchId, long productId) {
    }

    private record BalanceState(BigDecimal quantity,
                                BigDecimal reservedQuantity,
                                long version) {
    }

    private record BranchProductKey(int branchId, long productId) {
    }

    private record SnapshotLine(long documentLineId,
                                int lineNumber,
                                long productId,
                                BigDecimal processedQuantity,
                                BigDecimal unitCost,
                                List<SnapshotPosting> postings) {
    }

    private record SnapshotPosting(int branchId,
                                   BigDecimal quantityDelta,
                                   String movementType,
                                   Integer fromBranchId,
                                   Integer toBranchId) {
    }

    private record CanonicalComplete(long documentId,
                                     long expectedVersion,
                                     boolean createBackorder,
                                     List<CanonicalCompleteLine> lines) {
    }

    private record CanonicalCompleteLine(long documentLineId, BigDecimal quantity) {
    }

    private record CanonicalReverse(long documentId, long expectedVersion, String reason) {
    }
}
