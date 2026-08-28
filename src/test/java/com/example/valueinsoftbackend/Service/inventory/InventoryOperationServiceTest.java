package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryOperation.DbInventoryOperationRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentStatus;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryDocumentType;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationAction;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryOperationModels;
import com.example.valueinsoftbackend.Model.InventoryOperation.InventoryQuantityDirection;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryOperationServiceTest {

    private DbInventoryOperationRepository repository;
    private AuthorizationService authorizationService;
    private InventoryOperationService service;

    @BeforeEach
    void setUp() {
        repository = mock(DbInventoryOperationRepository.class);
        authorizationService = mock(AuthorizationService.class);
        service = new InventoryOperationService(
                repository,
                authorizationService,
                new ObjectMapper().findAndRegisterModules()
        );
    }

    @Test
    void submitUsesPersistedApprovalRequirementAndOptimisticVersion() {
        AtomicReference<String> requestHash = new AtomicReference<>();
        doAnswer(invocation -> {
            requestHash.set(invocation.getArgument(5));
            return null;
        }).when(repository).claimCommand(
                eq(11), eq(7), eq(42L), eq("SUBMIT"), eq("submit-42-v2"),
                anyString(), eq("stock.manager"));
        when(repository.findCommandForUpdate(11, 7, "SUBMIT", "submit-42-v2"))
                .thenAnswer(invocation -> Optional.of(
                        new DbInventoryOperationRepository.CommandRecord(
                                91L, 42L, requestHash.get(), "PENDING", null)));
        when(repository.findHeaderForUpdate(11, 7, 42L)).thenReturn(Optional.of(
                new DbInventoryOperationRepository.DocumentHeader(
                        42L, InventoryDocumentStatus.DRAFT, true, 2L)));
        when(repository.transition(
                11, 7, 42L,
                InventoryDocumentStatus.DRAFT,
                InventoryDocumentStatus.PENDING_APPROVAL,
                2L, "SUBMIT", "stock.manager", null
        )).thenReturn(1);
        when(repository.findSummary(11, 7, 42L)).thenReturn(Optional.of(
                summary(InventoryDocumentStatus.PENDING_APPROVAL, true, 3L)));
        when(repository.findLines(11, 42L)).thenReturn(List.of());
        when(repository.findAttachments(11, 42L)).thenReturn(List.of());
        when(repository.completeCommand(eq(11), eq(91L), eq(42L), any())).thenReturn(1);
        when(authorizationService.hasAuthenticatedCapability(
                eq("stock.manager"), eq(11), eq(7), anyString())).thenReturn(true);

        InventoryOperationService.CommandResult result = service.submit(
                "stock.manager", 11, 7, 42L,
                new InventoryOperationModels.TransitionRequest(2L, "submit-42-v2", null)
        );

        assertFalse(result.replay());
        assertEquals(InventoryDocumentStatus.PENDING_APPROVAL, result.response().status());
        assertEquals(Set.of(
                InventoryOperationAction.APPROVE,
                InventoryOperationAction.CANCEL), result.response().allowedActions());
        assertFalse(result.response().allowedActions().contains(InventoryOperationAction.COMPLETE));
        assertFalse(result.response().allowedActions().contains(InventoryOperationAction.REVERSE));
        verify(repository).insertApproval(
                11, 42L, "SUBMITTED",
                InventoryDocumentStatus.DRAFT,
                InventoryDocumentStatus.PENDING_APPROVAL,
                "stock.manager", null);
    }

    @Test
    void listReturnsExactPageMetadataAndRedactsCostWithoutCapability() {
        when(repository.list(
                11, 7, InventoryDocumentStatus.DRAFT, InventoryDocumentType.RECEIPT,
                "REC", 1, 25
        )).thenReturn(List.of(summary(InventoryDocumentStatus.DRAFT, false, 0L)));
        when(repository.count(
                11, 7, InventoryDocumentStatus.DRAFT, InventoryDocumentType.RECEIPT, "REC"
        )).thenReturn(26L);
        grantLifecycleButNotCost();

        InventoryOperationModels.PageResponse page = service.list(
                "inventory.clerk", 11, 7,
                InventoryDocumentStatus.DRAFT, InventoryDocumentType.RECEIPT,
                "REC", 1, 25
        );

        assertEquals(1, page.page());
        assertEquals(25, page.size());
        assertEquals(26L, page.totalElements());
        assertEquals(2, page.totalPages());
        assertEquals(1, page.items().size());
        assertNull(page.items().getFirst().totalValue());
        assertEquals(Set.of(
                InventoryOperationAction.SUBMIT,
                InventoryOperationAction.CANCEL), page.items().getFirst().allowedActions());
    }

    @Test
    void detailRedactsHeaderAndLineCostWithoutPricingCapability() {
        when(repository.findSummary(11, 7, 42L)).thenReturn(Optional.of(
                summary(InventoryDocumentStatus.IN_PROGRESS, false, 4L)));
        when(repository.findLines(11, 42L)).thenReturn(List.of(
                new InventoryOperationModels.LineResponse(
                        5L, 1, 101L, "Widget", "SKU-1", "QUANTITY",
                        InventoryQuantityDirection.IN, "PCS",
                        BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN,
                        BigDecimal.valueOf(2.5), null, null,
                        new ObjectMapper().createObjectNode(), 0L)));
        when(repository.findAttachments(11, 42L)).thenReturn(List.of());
        grantLifecycleButNotCost();

        InventoryOperationModels.DetailResponse response =
                service.detail("inventory.clerk", 11, 7, 42L);

        assertNull(response.totalValue());
        assertNull(response.lines().getFirst().unitCost());
        assertEquals(Set.of(InventoryOperationAction.CANCEL), response.allowedActions());
    }

    @Test
    void completedCreateCommandReplaysWithoutAllocatingAnotherDocumentNumber() {
        InventoryOperationModels.CreateRequest request = createRequest(
                InventoryDocumentType.RECEIPT, null, null, "create-replay");
        AtomicReference<String> requestHash = new AtomicReference<>();
        doAnswer(invocation -> {
            requestHash.set(invocation.getArgument(5));
            return null;
        }).when(repository).claimCommand(
                eq(11), eq(7), eq(null), eq("CREATE"), eq("create-replay"),
                anyString(), eq("inventory.clerk"));
        when(repository.findCommandForUpdate(11, 7, "CREATE", "create-replay"))
                .thenAnswer(invocation -> Optional.of(
                        new DbInventoryOperationRepository.CommandRecord(
                                92L, 42L, requestHash.get(), "COMPLETED",
                                new ObjectMapper().findAndRegisterModules().valueToTree(
                                        InventoryOperationModels.DetailResponse.from(
                                                summary(InventoryDocumentStatus.DRAFT, false, 0L),
                                                List.of(), List.of())))));
        grantLifecycleButNotCost();

        InventoryOperationService.CommandResult result =
                service.createDraft("inventory.clerk", request);

        assertEquals(42L, result.response().documentId());
        assertEquals(true, result.replay());
        verify(repository, never()).nextDocumentNumber(anyInt(), anyInt(), any(), any());
        verify(repository, never()).insertDocument(
                anyInt(), anyInt(), anyString(), any(), anyBoolean(),
                any(), any(), any(), any(), any(), anyString(), any(), anyString());
    }

    @Test
    void reusedIdempotencyKeyWithDifferentPayloadIsRejected() {
        InventoryOperationModels.CreateRequest request = createRequest(
                InventoryDocumentType.RECEIPT, null, null, "create-conflict");
        when(repository.findCommandForUpdate(11, 7, "CREATE", "create-conflict"))
                .thenReturn(Optional.of(new DbInventoryOperationRepository.CommandRecord(
                        93L, 42L, "different-request-hash", "COMPLETED", null)));

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.createDraft("inventory.clerk", request)
        );

        assertEquals("IDEMPOTENCY_KEY_PAYLOAD_CONFLICT", error.getCode());
        verify(repository, never()).nextDocumentNumber(anyInt(), anyInt(), any(), any());
    }

    @Test
    void staleExpectedVersionIsRejectedBeforeStateMutation() {
        AtomicReference<String> requestHash = stubPendingTransitionCommand("SUBMIT", "stale-v2");
        when(repository.findCommandForUpdate(11, 7, "SUBMIT", "stale-v2"))
                .thenAnswer(invocation -> Optional.of(
                        new DbInventoryOperationRepository.CommandRecord(
                                94L, 42L, requestHash.get(), "PENDING", null)));
        when(repository.findHeaderForUpdate(11, 7, 42L)).thenReturn(Optional.of(
                new DbInventoryOperationRepository.DocumentHeader(
                        42L, InventoryDocumentStatus.DRAFT, true, 3L)));

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.submit(
                        "stock.manager", 11, 7, 42L,
                        new InventoryOperationModels.TransitionRequest(2L, "stale-v2", null))
        );

        assertEquals("INVENTORY_OPERATION_VERSION_CONFLICT", error.getCode());
        verify(repository, never()).transition(
                anyInt(), anyInt(), anyLong(), any(), any(),
                anyLong(), anyString(), anyString(), any());
    }

    @Test
    void illegalLifecycleTransitionIsRejectedBeforeStateMutation() {
        AtomicReference<String> requestHash = stubPendingTransitionCommand("SUBMIT", "submit-approved");
        when(repository.findCommandForUpdate(11, 7, "SUBMIT", "submit-approved"))
                .thenAnswer(invocation -> Optional.of(
                        new DbInventoryOperationRepository.CommandRecord(
                                95L, 42L, requestHash.get(), "PENDING", null)));
        when(repository.findHeaderForUpdate(11, 7, 42L)).thenReturn(Optional.of(
                new DbInventoryOperationRepository.DocumentHeader(
                        42L, InventoryDocumentStatus.APPROVED, true, 4L)));

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.submit(
                        "stock.manager", 11, 7, 42L,
                        new InventoryOperationModels.TransitionRequest(
                                4L, "submit-approved", null))
        );

        assertEquals("INVENTORY_OPERATION_STATUS_CONFLICT", error.getCode());
        verify(repository, never()).transition(
                anyInt(), anyInt(), anyLong(), any(), any(),
                anyLong(), anyString(), anyString(), any());
    }

    @Test
    void internalTransferSourceMustMatchAuthorizedBranchScope() {
        InventoryOperationModels.CreateRequest request = createRequest(
                InventoryDocumentType.INTERNAL_TRANSFER, 8, 9, "transfer-wrong-source");

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.createDraft("inventory.clerk", request)
        );

        assertEquals("INVENTORY_TRANSFER_SOURCE_SCOPE_INVALID", error.getCode());
        verify(repository, never()).claimCommand(
                anyInt(), anyInt(), any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void nonTransferRejectsTransferOnlyBranchFields() {
        InventoryOperationModels.CreateRequest request = createRequest(
                InventoryDocumentType.RECEIPT, 7, null, "receipt-with-source");

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.createDraft("inventory.clerk", request)
        );

        assertEquals("INVENTORY_OPERATION_BRANCH_FIELDS_INVALID", error.getCode());
        verify(repository, never()).claimCommand(
                anyInt(), anyInt(), any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void canonicalCreateHashExcludesIdempotencyKeyAndNormalizesQuantity() {
        List<String> hashes = new ArrayList<>();
        doAnswer(invocation -> {
            hashes.add(invocation.getArgument(5));
            return null;
        }).when(repository).claimCommand(
                anyInt(), anyInt(), any(), eq("CREATE"), anyString(), anyString(), anyString());
        when(repository.findCommandForUpdate(11, 7, "CREATE", "canonical-a"))
                .thenReturn(Optional.empty());
        when(repository.findCommandForUpdate(11, 7, "CREATE", "canonical-b"))
                .thenReturn(Optional.empty());
        InventoryOperationModels.CreateRequest first = createRequest(
                InventoryDocumentType.RECEIPT, null, null, "canonical-a");
        InventoryOperationModels.CreateRequest second =
                new InventoryOperationModels.CreateRequest(
                        11, 7, InventoryDocumentType.RECEIPT,
                        null, null, LocalDate.of(2026, 7, 29),
                        null, null, " egp ", null, "canonical-b",
                        List.of(new InventoryOperationModels.LineRequest(
                                101L, null, new BigDecimal("10.000"),
                                " pcs ", null, Map.of())),
                        List.of());

        assertThrows(ApiException.class, () -> service.createDraft("inventory.clerk", first));
        assertThrows(ApiException.class, () -> service.createDraft("inventory.clerk", second));

        assertEquals(2, hashes.size());
        assertEquals(hashes.get(0), hashes.get(1));
    }

    @Test
    void listCapsOffsetBeforeRepositoryQuery() {
        when(repository.list(
                11, 7, null, null, null, 40_000, 25
        )).thenReturn(List.of());
        when(repository.count(11, 7, null, null, null)).thenReturn(0L);
        grantLifecycleButNotCost();

        InventoryOperationModels.PageResponse response =
                service.list("inventory.clerk", 11, 7, null, null, null, Integer.MAX_VALUE, 25);

        assertEquals(40_000, response.page());
        verify(repository).list(11, 7, null, null, null, 40_000, 25);
    }

    private AtomicReference<String> stubPendingTransitionCommand(String commandType, String key) {
        AtomicReference<String> requestHash = new AtomicReference<>();
        doAnswer(invocation -> {
            requestHash.set(invocation.getArgument(5));
            return null;
        }).when(repository).claimCommand(
                eq(11), eq(7), eq(42L), eq(commandType), eq(key),
                anyString(), eq("stock.manager"));
        return requestHash;
    }

    private InventoryOperationModels.CreateRequest createRequest(
            InventoryDocumentType type,
            Integer sourceBranchId,
            Integer destinationBranchId,
            String idempotencyKey) {
        return new InventoryOperationModels.CreateRequest(
                11, 7, type, sourceBranchId, destinationBranchId,
                LocalDate.of(2026, 7, 29), null, null, "EGP", null,
                idempotencyKey,
                List.of(new InventoryOperationModels.LineRequest(
                        101L,
                        type == InventoryDocumentType.INTERNAL_TRANSFER
                                ? InventoryQuantityDirection.OUT
                                : InventoryQuantityDirection.IN,
                        BigDecimal.TEN, "PCS", null, null)),
                List.of()
        );
    }

    private void grantLifecycleButNotCost() {
        when(authorizationService.hasAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString()))
                .thenAnswer(invocation ->
                        !"inventory.pricing.cost.read".equals(invocation.getArgument(3)));
    }

    private InventoryOperationModels.SummaryResponse summary(
            InventoryDocumentStatus status,
            boolean approvalRequired,
            long version) {
        OffsetDateTime now = OffsetDateTime.parse("2026-07-29T10:15:30+02:00");
        return new InventoryOperationModels.SummaryResponse(
                42L, "REC-2026-7-000042", InventoryDocumentType.RECEIPT,
                status, approvalRequired, 11, 7, null, null,
                LocalDate.of(2026, 7, 29), null, null, null,
                1, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN,
                "EGP", BigDecimal.valueOf(25), "Test document",
                "inventory.clerk", now, now,
                null, null, null, null, version, Set.of()
        );
    }
}
