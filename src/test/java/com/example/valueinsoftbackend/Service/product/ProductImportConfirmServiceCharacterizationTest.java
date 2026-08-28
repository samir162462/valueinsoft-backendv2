package com.example.valueinsoftbackend.Service.product;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosProductCommandRepository;
import com.example.valueinsoftbackend.DatabaseRequests.InventoryImport.ProductImportRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Configuration.BusinessPackageConfig;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmRequest;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportConfirmResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportStagedRow;
import com.example.valueinsoftbackend.Service.BusinessPackageCatalogService;
import com.example.valueinsoftbackend.Service.inventory.InventoryProductReceiptService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.util.LinkedHashMap;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductImportConfirmServiceCharacterizationTest {

    private ProductImportRepository repository;
    private DbPosProductCommandRepository productCommands;
    private InventoryProductReceiptService receiptService;
    private ProductImportConfirmService service;

    @BeforeEach
    void setUp() {
        repository = mock(ProductImportRepository.class);
        productCommands = mock(DbPosProductCommandRepository.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        ProductImportAuditService audit = mock(ProductImportAuditService.class);
        receiptService = mock(InventoryProductReceiptService.class);
        BusinessPackageCatalogService packages = mock(BusinessPackageCatalogService.class);
        BusinessPackageConfig businessPackage = new BusinessPackageConfig();
        businessPackage.setPackageId("mobile_shop");
        when(packages.getAssignedBusinessPackageForTenant(7)).thenReturn(businessPackage);

        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(mock(TransactionStatus.class));
        service = new ProductImportConfirmService(repository, productCommands, authorization, audit,
                receiptService, packages, transactions);

        when(repository.findBatchForUpdate(7, 99L)).thenReturn(Map.of(
                "branch_id", 11,
                "mode", "UPSERT",
                "status", "VALIDATED"));
        when(repository.supplierIdsByName(7, 11)).thenReturn(Map.of("ACME", 9));
    }

    @Test
    void processesAllStandardRowsBeforeSerializedGroupsAndPreservesCounts() {
        ProductImportStagedRow inserted = standardRow(1L, 2, "INSERT", null, "Insert product");
        ProductImportStagedRow updated = standardRow(2L, 3, "UPDATE", 42L, "Update product");
        ProductImportStagedRow unitOne = serializedRow(3L, 4, "GROUP-A", "111111111111119");
        ProductImportStagedRow unitTwo = serializedRow(4L, 5, "GROUP-A", "222222222222228");
        when(repository.importProgressSnapshot(7, 99L)).thenReturn(
                new ProductImportRepository.ImportProgressSnapshot(4, 0, 0, 1, 0));
        when(repository.eligibleStandardRowsAfter(7, 99L, 0, 500))
                .thenReturn(List.of(inserted, updated));
        when(repository.eligibleSerializedGroupsAfterRowNumber(7, 99L, 0, 250))
                .thenReturn(List.of(new ProductImportRepository.SerializedGroupCursor("GROUP-A", 4)));
        when(repository.eligibleSerializedRowsByGroup(7, 99L, "GROUP-A", 501))
                .thenReturn(List.of(unitOne, unitTwo));
        when(productCommands.addProduct(any(), eq("11"), eq(7))).thenReturn(101L);

        ProductImportConfirmResponse response = service.confirm(
                "owner", 7, 11, 99L, new ProductImportConfirmRequest());

        assertEquals("IMPORTED", response.status());
        assertEquals(4, response.eligibleRows());
        assertEquals(3, response.insertedRows());
        assertEquals(1, response.updatedRows());
        assertEquals(1, response.skippedRows());
        assertEquals(0, response.failedRows());
        assertTrue(response.completed());

        InOrder order = inOrder(productCommands, repository, receiptService);
        order.verify(productCommands).addProduct(any(), eq("11"), eq(7));
        order.verify(repository).markRowImported(7, 1L, 101L);
        order.verify(productCommands).updateProductMetadata(any(), eq("11"), eq(7));
        order.verify(repository).markRowUpdated(7, 2L, 42L);
        order.verify(receiptService).receiveProduct(eq("owner"), any());
        order.verify(repository).markRowImported(7, 3L, 500L);
        order.verify(repository).markRowImported(7, 4L, 500L);
        verify(repository).finalizeImportBatch(7, 99L, 3, 1, 1, 0);
        verify(repository, never()).eligibleRowsForImport(anyInt(), anyLong());
        verify(repository).eligibleStandardRowsAfter(7, 99L, 0, 500);
        verify(repository).eligibleStandardRowsAfter(7, 99L, 3, 500);
        verify(repository).eligibleSerializedGroupsAfterRowNumber(7, 99L, 0, 250);
        verify(repository).eligibleSerializedGroupsAfterRowNumber(7, 99L, 4, 250);
    }

    @Test
    void rowAndGroupFailuresAreRecordedAndLaterWorkContinues() {
        ProductImportStagedRow failedInsert = standardRow(1L, 2, "INSERT", null, "Broken product");
        ProductImportStagedRow updated = standardRow(2L, 3, "UPDATE", 42L, "Update product");
        ProductImportStagedRow unitOne = serializedRow(3L, 4, "GROUP-A", "111111111111119");
        ProductImportStagedRow unitTwo = serializedRow(4L, 5, "GROUP-A", "222222222222228");
        when(repository.importProgressSnapshot(7, 99L)).thenReturn(
                new ProductImportRepository.ImportProgressSnapshot(4, 0, 0, 0, 0));
        when(repository.eligibleStandardRowsAfter(7, 99L, 0, 500))
                .thenReturn(List.of(failedInsert, updated));
        when(repository.eligibleSerializedGroupsAfterRowNumber(7, 99L, 0, 250))
                .thenReturn(List.of(new ProductImportRepository.SerializedGroupCursor("GROUP-A", 4)));
        when(repository.eligibleSerializedRowsByGroup(7, 99L, "GROUP-A", 501))
                .thenReturn(List.of(unitOne, unitTwo));
        when(productCommands.addProduct(any(), eq("11"), eq(7)))
                .thenThrow(new IllegalStateException("standard failed"));
        when(receiptService.receiveProduct(eq("owner"), any()))
                .thenThrow(new IllegalStateException("receipt failed"));

        ProductImportConfirmResponse response = service.confirm(
                "owner", 7, 11, 99L, new ProductImportConfirmRequest());

        assertEquals("IMPORTED_WITH_ERRORS", response.status());
        assertEquals(0, response.insertedRows());
        assertEquals(1, response.updatedRows());
        assertEquals(3, response.failedRows());
        assertFalse(response.completed());
        verify(repository).markRowImportFailed(
                7, 11, 99L, 1L, 2, "IMPORT_ROW_FAILED", "standard failed");
        verify(repository).markRowUpdated(7, 2L, 42L);
        verify(repository).markRowImportFailed(
                7, 11, 99L, 3L, 4, "IMPORT_GROUP_FAILED", "receipt failed");
        verify(repository).markRowImportFailed(
                7, 11, 99L, 4L, 5, "IMPORT_GROUP_FAILED", "receipt failed");
        verify(repository).finalizeImportBatch(7, 99L, 0, 1, 0, 3);
    }

    @Test
    void staleImportingBatchResumesFromPersistedProgressWithoutReprocessingCompletedRows() {
        Map<String, Object> importing = new HashMap<>();
        importing.put("branch_id", 11);
        importing.put("mode", "UPSERT");
        importing.put("status", "IMPORTING");
        importing.put("confirmed_by", "owner");
        importing.put("confirmed_at", Timestamp.from(Instant.now().minus(6, ChronoUnit.MINUTES)));
        importing.put("confirm_payment_option", "LATER");
        when(repository.findBatchForUpdate(7, 99L)).thenReturn(importing);
        when(repository.importProgressSnapshot(7, 99L)).thenReturn(
                new ProductImportRepository.ImportProgressSnapshot(4, 2, 1, 1, 0));

        ProductImportConfirmResponse response = service.confirm(
                "owner", 7, 11, 99L, new ProductImportConfirmRequest());

        assertEquals("IMPORTED", response.status());
        assertEquals(4, response.eligibleRows());
        assertEquals(2, response.insertedRows());
        assertEquals(1, response.updatedRows());
        assertEquals(1, response.skippedRows());
        verify(repository).finalizeImportBatch(7, 99L, 2, 1, 1, 0);
        verify(productCommands, never()).addProduct(any(), anyString(), anyInt());
        verify(productCommands, never()).updateProductMetadata(any(), anyString(), anyInt());
        verify(receiptService, never()).receiveProduct(anyString(), any());
    }

    @Test
    void recentImportingBatchRejectsConcurrentRetry() {
        Map<String, Object> importing = new HashMap<>();
        importing.put("branch_id", 11);
        importing.put("mode", "UPSERT");
        importing.put("status", "IMPORTING");
        importing.put("confirmed_by", "owner");
        importing.put("confirmed_at", Timestamp.from(Instant.now()));
        when(repository.findBatchForUpdate(7, 99L)).thenReturn(importing);

        ApiException failure = assertThrows(ApiException.class, () -> service.confirm(
                "owner", 7, 11, 99L, new ProductImportConfirmRequest()));

        assertEquals("IMPORT_BATCH_IN_PROGRESS", failure.getCode());
        verify(repository, never()).markBatchImporting(
                anyInt(), anyLong(), anyString(), anyString(), any());
    }

    @Test
    void staleRetryRejectsDifferentPaymentSettings() {
        Map<String, Object> importing = new HashMap<>();
        importing.put("branch_id", 11);
        importing.put("mode", "UPSERT");
        importing.put("status", "IMPORTING");
        importing.put("confirmed_by", "owner");
        importing.put("confirmed_at", Timestamp.from(Instant.now().minus(6, ChronoUnit.MINUTES)));
        importing.put("confirm_payment_option", "FULL");
        importing.put("confirm_payment_method", "Cash");
        when(repository.findBatchForUpdate(7, 99L)).thenReturn(importing);

        ApiException failure = assertThrows(ApiException.class, () -> service.confirm(
                "owner", 7, 11, 99L, new ProductImportConfirmRequest()));

        assertEquals("IMPORT_CONFIRM_SETTINGS_MISMATCH", failure.getCode());
        verify(repository, never()).markBatchImporting(
                anyInt(), anyLong(), anyString(), anyString(), any());
    }

    @Test
    void oversizedSerializedGroupRejectsBeforeAnyImportMutation() {
        when(repository.maxEligibleSerializedGroupSize(7, 99L)).thenReturn(501);

        ApiException failure = assertThrows(ApiException.class, () -> service.confirm(
                "owner", 7, 11, 99L, new ProductImportConfirmRequest()));

        assertEquals("IMPORT_SERIALIZED_GROUP_TOO_LARGE", failure.getCode());
        verify(repository, never()).markBatchImporting(
                anyInt(), anyLong(), anyString(), anyString(), any());
        verify(productCommands, never()).addProduct(any(), anyString(), anyInt());
    }

    private ProductImportStagedRow standardRow(long rowId, int rowNumber, String action,
                                                Long existingProductId, String name) {
        return new ProductImportStagedRow(rowId, rowNumber, "VALID", action, existingProductId,
                baseData(name));
    }

    private ProductImportStagedRow serializedRow(long rowId, int rowNumber, String groupKey,
                                                  String identifier) {
        Map<String, String> data = baseData("Serialized phone");
        data.put("_tracking_type", "IMEI");
        data.put("_group_key", groupKey);
        data.put("_unit_identifier", identifier);
        data.put("_unit_cost", "100");
        data.put("supplier_name", "Acme");
        return new ProductImportStagedRow(rowId, rowNumber, "VALID", "INSERT", 500L, data);
    }

    private Map<String, String> baseData(String name) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("product_name", name);
        data.put("barcode", "BAR-" + name.replace(' ', '-'));
        data.put("category", "Phones");
        data.put("subcategory", "General");
        data.put("unit_code", "PCS");
        data.put("purchase_price", "100");
        data.put("selling_price", "120");
        data.put("wholesale_price", "110");
        data.put("opening_stock_quantity", "1");
        data.put("product_state", "NEW");
        return data;
    }
}
