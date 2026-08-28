package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbInventoryProductReceiptRepository;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbInventoryProductReceiptRepository.ProductReceiptProductSnapshot;
import com.example.valueinsoftbackend.DatabaseRequests.InventoryDraft.DbInventoryDraftRepository;
import com.example.valueinsoftbackend.DatabaseRequests.InventoryImport.ProductImportRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftKind;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftStatus;
import com.example.valueinsoftbackend.Model.Inventory.TrackingType;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptOperationMode;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptDetailsRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptRequest;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.Service.product.ProductImportConfirmService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryDraftServiceTest {
    private DbInventoryDraftRepository repository;
    private DbUsers dbUsers;
    private AuthorizationService authorization;
    private InventoryProductReceiptService receiptService;
    private InventoryCatalogService catalogService;
    private ProductImportConfirmService importService;
    private ProductImportRepository importRepository;
    private DbInventoryProductReceiptRepository receiptRepository;
    private ObjectMapper mapper;
    private InventoryDraftService service;

    @BeforeEach
    void setUp() {
        repository = mock(DbInventoryDraftRepository.class);
        dbUsers = mock(DbUsers.class);
        authorization = mock(AuthorizationService.class);
        receiptService = mock(InventoryProductReceiptService.class);
        catalogService = mock(InventoryCatalogService.class);
        importService = mock(ProductImportConfirmService.class);
        importRepository = mock(ProductImportRepository.class);
        receiptRepository = mock(DbInventoryProductReceiptRepository.class);
        mapper = new ObjectMapper().findAndRegisterModules();
        service = new InventoryDraftService(repository, dbUsers, authorization,
                receiptService, catalogService, importService, importRepository, receiptRepository, mapper);
    }

    @Test
    void makerCannotApproveOwnDraftEvenWhenOwner() {
        when(dbUsers.getUserByUserNameOrEmail("owner")).thenReturn(user(42, "owner", "Owner"));
        when(repository.findByIdForUpdate(11, 7, 99L)).thenReturn(Optional.of(
                draft(42, InventoryDraftStatus.PENDING_APPROVAL, 3L)));

        ApiException error = assertThrows(ApiException.class, () -> service.approve(
                "owner : Owner", 11, 7, 99L,
                new InventoryDraftModels.CommandRequest(3L, "approve-99", null)));

        assertEquals("INVENTORY_DRAFT_MAKER_CHECKER_REQUIRED", error.getCode());
        verify(receiptService, never()).receiveProduct(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any());
        verify(repository, never()).complete(anyInt(), anyInt(), anyLong(), anyInt(),
                org.mockito.ArgumentMatchers.anyString(), anyLong(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void submissionFailsClosedWhenNoDistinctEligibleCheckerExists() {
        User maker = user(42, "maker", "InventoryClerk");
        when(dbUsers.getUserByUserNameOrEmail("maker")).thenReturn(maker);
        when(dbUsers.getUsersForCompany(11, 7)).thenReturn(List.of(maker));
        when(repository.findByIdForUpdate(11, 7, 99L)).thenReturn(Optional.of(
                draft(42, InventoryDraftStatus.DRAFT, 0L)));
        when(repository.beginCommand(eq(11), eq(7), eq(99L), eq("SUBMIT"), eq("submit-99"), anyString(), eq(42)))
                .thenReturn(true);
        when(repository.policy(11, 7)).thenReturn(
                new DbInventoryDraftRepository.PolicyRecord("MAKER_CHECKER", 0L));

        ApiException error = assertThrows(ApiException.class, () -> service.submit(
                "maker", 11, 7, 99L,
                new InventoryDraftModels.CommandRequest(0L, "submit-99", null)));

        assertEquals("INVENTORY_DRAFT_NO_ELIGIBLE_CHECKER", error.getCode());
        verify(repository, never()).submit(anyInt(), anyInt(), anyLong(), anyInt(),
                org.mockito.ArgumentMatchers.anyString(), anyLong(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void reusedCommandKeyWithDifferentRequestIsRejected() {
        when(dbUsers.getUserByUserNameOrEmail("maker")).thenReturn(user(42, "maker", "InventoryClerk"));
        DbInventoryDraftRepository.DraftRecord draft = draft(42, InventoryDraftStatus.DRAFT, 0L);
        when(repository.findById(11, 7, 99L)).thenReturn(Optional.of(draft));
        when(repository.beginCommand(eq(11), eq(7), eq(99L), eq("EDIT"), eq("edit-99"), anyString(), eq(42)))
                .thenReturn(false);
        when(repository.findCommand(11, 7, "EDIT", "edit-99")).thenReturn(Optional.of(
                new DbInventoryDraftRepository.CommandRecord(5L, 99L, "different-hash",
                        "COMPLETED", mapper.createObjectNode(), 42)));

        ApiException error = assertThrows(ApiException.class, () -> service.update(
                "maker", 11, 7, 99L,
                new InventoryDraftModels.UpdateRequest(0L, draft.payload(), "edit-99")));

        assertEquals("INVENTORY_DRAFT_IDEMPOTENCY_CONFLICT", error.getCode());
        verify(repository, never()).updatePayload(anyInt(), anyInt(), anyLong(), anyInt(),
                anyLong(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void allowedActionsDoNotInferRejectFromApprovePermission() {
        when(dbUsers.getUserByUserNameOrEmail("checker")).thenReturn(user(84, "checker", "BranchManager"));
        when(repository.findById(11, 7, 99L)).thenReturn(Optional.of(
                draft(42, InventoryDraftStatus.PENDING_APPROVAL, 3L)));
        when(authorization.hasAuthenticatedCapability("checker", 11, 7,
                "inventory.pricing.cost.read")).thenReturn(true);
        when(authorization.hasAuthenticatedCapability("checker", 11, 7,
                "inventory.draft.approve")).thenReturn(true);
        when(authorization.hasAuthenticatedCapability("checker", 11, 7,
                "inventory.draft.reject")).thenReturn(false);

        InventoryDraftModels.DraftResponse response = service.detail("checker", 11, 7, 99L);

        assertFalse(response.ownDraft());
        assertTrue(response.allowedActions().contains("APPROVE"));
        assertFalse(response.allowedActions().contains("REJECT"));
    }

    @Test
    void allowedActionsRequireCreatePermissionBeforeOfferingClone() {
        when(dbUsers.getUserByUserNameOrEmail("reader")).thenReturn(user(84, "reader", "Custom"));
        when(repository.findById(11, 7, 99L)).thenReturn(Optional.of(
                draft(42, InventoryDraftStatus.REJECTED, 4L)));
        when(authorization.hasAuthenticatedCapability("reader", 11, 7,
                "inventory.draft.create")).thenReturn(false);

        InventoryDraftModels.DraftResponse response = service.detail("reader", 11, 7, 99L);

        assertFalse(response.allowedActions().contains("CLONE"));
    }

    @Test
    void detailExposesPlainBusinessPayloadInsteadOfJsonNodeInternals() {
        when(dbUsers.getUserByUserNameOrEmail("maker")).thenReturn(user(42, "maker", "InventoryClerk"));
        when(repository.findById(11, 7, 99L)).thenReturn(Optional.of(
                draft(42, InventoryDraftStatus.DRAFT, 0L)));

        InventoryDraftModels.DraftResponse response = service.detail("maker", 11, 7, 99L);

        assertTrue(response.ownDraft());
        assertTrue(response.payload() instanceof Map<?, ?>);
        assertEquals(501L, ((Map<?, ?>) response.payload()).get("importBatchId"));
    }

    @Test
    void existingProductReceiptDraftFailsClosedWhenProductIsNotActive() {
        when(dbUsers.getUserByUserNameOrEmail("maker")).thenReturn(user(42, "maker", "InventoryClerk"));
        ProductReceiptRequest request = new ProductReceiptRequest();
        request.setCompanyId(11);
        request.setBranchId(7);
        request.setOperationMode(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT);
        request.setExistingProductId(3203L);
        request.setReceipt(new ProductReceiptDetailsRequest());
        request.setIdempotencyKey("missing-product-3203");
        when(receiptRepository.findProductForUpdate(11, 3203L)).thenReturn(Optional.empty());

        ApiException error = assertThrows(ApiException.class,
                () -> service.createReceiptDraft("maker", request));

        assertEquals("PRODUCT_NOT_FOUND", error.getCode());
    }

    @Test
    void checkerCannotApproveLegacyDraftWithUnresolvedProductReference() {
        when(dbUsers.getUserByUserNameOrEmail("checker")).thenReturn(user(84, "checker", "BranchManager"));
        ObjectNode payload = mapper.createObjectNode();
        payload.putObject("receiptRequest").put("existingProductId", 3203L);
        when(repository.findById(11, 7, 99L)).thenReturn(Optional.of(
                draft(42, InventoryDraftStatus.PENDING_APPROVAL, 3L,
                        InventoryDraftKind.PRODUCT_RECEIPT_EXISTING, payload)));
        when(authorization.hasAuthenticatedCapability("checker", 11, 7,
                "inventory.pricing.cost.read")).thenReturn(true);
        when(authorization.hasAuthenticatedCapability("checker", 11, 7,
                "inventory.draft.approve")).thenReturn(true);
        when(authorization.hasAuthenticatedCapability("checker", 11, 7,
                "inventory.draft.reject")).thenReturn(true);

        InventoryDraftModels.DraftResponse response = service.detail("checker", 11, 7, 99L);

        assertFalse(response.allowedActions().contains("APPROVE"));
        assertTrue(response.allowedActions().contains("REJECT"));
    }

    @Test
    void existingReceiptStoresServerOwnedFullProductSnapshot() {
        when(dbUsers.getUserByUserNameOrEmail("maker")).thenReturn(user(42, "maker", "InventoryClerk"));
        when(receiptRepository.findProductForUpdate(11, 3203L)).thenReturn(Optional.of(
                new ProductReceiptProductSnapshot(3203L, "Galaxy S26", "S26", "622100",
                        TrackingType.IMEI, "MOBILE", "SMARTPHONE")));
        when(catalogService.get(11, 7, 3203L)).thenReturn(Map.ofEntries(
                Map.entry("productId", 3203L), Map.entry("nameEn", "Galaxy S26"),
                Map.entry("brandName", "Samsung"), Map.entry("model", "S26 Ultra"),
                Map.entry("groupName", "Phones"), Map.entry("categoryName", "Android"),
                Map.entry("buyPrice", 40000), Map.entry("lowestPrice", 43000),
                Map.entry("sellPrice", 45000), Map.entry("attributes", Map.of("storage", "512GB"))));
        AtomicReference<ObjectNode> storedPayload = new AtomicReference<>();
        AtomicReference<String> storedHash = new AtomicReference<>();
        when(repository.insertDraft(eq(11), eq(7), anyString(),
                eq(InventoryDraftKind.PRODUCT_RECEIPT_EXISTING),
                org.mockito.ArgumentMatchers.any(), anyString(), eq("receipt-3203"), eq(42), eq("maker")))
                .thenAnswer(invocation -> {
                    storedPayload.set(((ObjectNode) invocation.getArgument(4)).deepCopy());
                    storedHash.set(invocation.getArgument(5));
                    return 99L;
                });
        when(repository.findById(11, 7, 99L)).thenAnswer(invocation -> Optional.of(
                draft(42, InventoryDraftStatus.DRAFT, 0L,
                        InventoryDraftKind.PRODUCT_RECEIPT_EXISTING, storedPayload.get(), storedHash.get())));
        ProductReceiptRequest request = new ProductReceiptRequest();
        request.setCompanyId(11);
        request.setBranchId(7);
        request.setOperationMode(ProductReceiptOperationMode.RECEIVE_EXISTING_PRODUCT);
        request.setExistingProductId(3203L);
        request.setReceipt(new ProductReceiptDetailsRequest());
        request.setIdempotencyKey("receipt-3203");

        InventoryDraftModels.DraftResponse response = service.createReceiptDraft("maker", request);

        Map<?, ?> responsePayload = (Map<?, ?>) response.payload();
        Map<?, ?> productSnapshot = (Map<?, ?>) responsePayload.get("productDraftSnapshot");
        assertEquals("Galaxy S26", productSnapshot.get("productName"));
        assertEquals("Samsung", productSnapshot.get("brandName"));
        assertEquals("S26 Ultra", productSnapshot.get("model"));
        assertEquals(Map.of("storage", "512GB"), productSnapshot.get("attributes"));
    }

    @Test
    void newImportDraftStoresBoundedFingerprintInsteadOfEligibleRows() {
        when(dbUsers.getUserByUserNameOrEmail("maker")).thenReturn(user(42, "maker", "InventoryClerk"));
        when(importRepository.eligibleRowsSnapshot(11, 501L)).thenReturn(
                new ProductImportRepository.EligibleRowsSnapshot("snapshot-sha256", 10_000));
        AtomicReference<ObjectNode> storedPayload = new AtomicReference<>();
        AtomicReference<String> storedHash = new AtomicReference<>();
        when(repository.insertDraft(eq(11), eq(7), anyString(), eq(InventoryDraftKind.PRODUCT_IMPORT),
                org.mockito.ArgumentMatchers.any(), anyString(), eq("import-501"), eq(42), eq("maker")))
                .thenAnswer(invocation -> {
                    storedPayload.set(((ObjectNode) invocation.getArgument(4)).deepCopy());
                    storedHash.set(invocation.getArgument(5));
                    return 99L;
                });
        when(repository.findById(11, 7, 99L)).thenAnswer(invocation -> Optional.of(
                draft(42, InventoryDraftStatus.COMPLETED, 0L, InventoryDraftKind.PRODUCT_IMPORT,
                        storedPayload.get(), storedHash.get())));

        InventoryDraftModels.DraftResponse response = service.createAndSubmitImport(
                "maker", 11, 7, 501L, new ProductImportConfirmRequest(), "import-501");

        Map<?, ?> payload = (Map<?, ?>) response.payload();
        assertEquals("snapshot-sha256", payload.get("importItemsFingerprint"));
        assertEquals(10_000, payload.get("importItemCount"));
        assertFalse(payload.containsKey("importItems"));
        verify(importRepository, never()).eligibleRowsForImport(anyInt(), anyLong());
    }

    private DbInventoryDraftRepository.DraftRecord draft(int makerUserId,
                                                          InventoryDraftStatus status,
                                                          long version) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("importBatchId", 501L);
        return draft(makerUserId, status, version, InventoryDraftKind.PRODUCT_IMPORT, payload);
    }

    private DbInventoryDraftRepository.DraftRecord draft(int makerUserId,
                                                          InventoryDraftStatus status,
                                                          long version,
                                                          InventoryDraftKind kind,
                                                          ObjectNode payload) {
        return draft(makerUserId, status, version, kind, payload, "payload-hash");
    }

    private DbInventoryDraftRepository.DraftRecord draft(int makerUserId,
                                                          InventoryDraftStatus status,
                                                          long version,
                                                          InventoryDraftKind kind,
                                                          ObjectNode payload,
                                                          String payloadHash) {
        OffsetDateTime now = OffsetDateTime.now();
        return new DbInventoryDraftRepository.DraftRecord(99L, "PDI-2026-99",
                kind, status, 11, 7, 1, payload,
                payloadHash, "MAKER_CHECKER", "create-99", makerUserId, "maker",
                status == InventoryDraftStatus.DRAFT ? null : makerUserId,
                status == InventoryDraftStatus.DRAFT ? null : "maker",
                status == InventoryDraftStatus.DRAFT ? null : now,
                null, null, null, null, null, null, null,
                status == InventoryDraftStatus.COMPLETED ? now : null,
                null, null, now, now, version);
    }

    private User user(int id, String name, String role) {
        return new User(id, name, "ignored", name + "@example.com", name, role,
                "01000000000", role, 1, 7, null);
    }
}
