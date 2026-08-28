package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryCatalog.InventoryCatalogRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogLifecycleRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryCatalog.InventoryCatalogProductSaveRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryCatalogServiceTest {

    private InventoryCatalogRepository repository;
    private InventoryCatalogService service;

    @BeforeEach
    void setUp() {
        repository = mock(InventoryCatalogRepository.class);
        service = new InventoryCatalogService(repository);
        when(repository.uomDimensions(1)).thenReturn(Map.of(
                "PCS", "COUNT",
                "BOX", "COUNT",
                "KILOGRAM", "WEIGHT"
        ));
    }

    @Test
    void addsBaseUnitAndNormalizesServiceInventoryTracking() {
        InventoryCatalogProductSaveRequest request = validRequest();
        request.setItemType("service");
        request.setTrackInventory(true);
        request.setUnits(new java.util.ArrayList<>());

        service.normalizeAndValidate(request, null, true);

        assertEquals("SERVICE", request.getItemType());
        assertFalse(request.getTrackInventory());
        assertEquals(1, request.getUnits().size());
        assertEquals("PCS", request.getUnits().getFirst().getUomCode());
        assertEquals(BigDecimal.ONE, request.getUnits().getFirst().getFactorToBase());
    }

    @Test
    void rejectsUnitFromDifferentDimension() {
        InventoryCatalogProductSaveRequest request = validRequest();
        InventoryCatalogProductSaveRequest.UnitInput unit = new InventoryCatalogProductSaveRequest.UnitInput();
        unit.setUomCode("KILOGRAM");
        unit.setFactorToBase(BigDecimal.ONE);
        request.setUnits(List.of(unit));

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.normalizeAndValidate(request, null, true)
        );

        assertEquals("INVENTORY_CATALOG_UOM_DIMENSION_MISMATCH", error.getCode());
    }

    @Test
    void rejectsInvalidPriceOrder() {
        InventoryCatalogProductSaveRequest request = validRequest();
        request.setSellPrice(80);
        request.setLowestPrice(90);
        request.setBuyPrice(50);

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.normalizeAndValidate(request, null, true)
        );

        assertEquals("INVENTORY_CATALOG_PRICE_ORDER_INVALID", error.getCode());
    }

    @Test
    void archiveWithStockRequiresExplicitForceWorkflow() {
        when(repository.findById(1, 2, 10L)).thenReturn(Optional.of(product(10L, 4L, "ACTIVE")));
        when(repository.unresolvedStock(1, 10L)).thenReturn(BigDecimal.valueOf(3));
        InventoryCatalogLifecycleRequest request = lifecycleRequest();

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.changeLifecycle(10L, request, "sam")
        );

        assertEquals("INVENTORY_CATALOG_ARCHIVE_STOCK_UNRESOLVED", error.getCode());
        verify(repository, never()).updateLifecycle(
                eq(1), anyLong(), anyLong(), eq("ARCHIVED"), eq(null), eq(false), eq("sam"));
    }

    @Test
    void forcedArchiveWithStockRequiresReason() {
        when(repository.findById(1, 2, 10L)).thenReturn(Optional.of(product(10L, 4L, "ACTIVE")));
        when(repository.unresolvedStock(1, 10L)).thenReturn(BigDecimal.ONE);
        InventoryCatalogLifecycleRequest request = lifecycleRequest();
        request.setForceWithStock(true);

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.changeLifecycle(10L, request, "sam")
        );

        assertEquals("INVENTORY_CATALOG_ARCHIVE_REASON_REQUIRED", error.getCode());
    }

    private InventoryCatalogProductSaveRequest validRequest() {
        InventoryCatalogProductSaveRequest request = new InventoryCatalogProductSaveRequest();
        request.setCompanyId(1);
        request.setBranchId(2);
        request.setNameEn("Test product");
        request.setSellPrice(100);
        request.setLowestPrice(80);
        request.setBuyPrice(50);
        return request;
    }

    private InventoryCatalogLifecycleRequest lifecycleRequest() {
        InventoryCatalogLifecycleRequest request = new InventoryCatalogLifecycleRequest();
        request.setCompanyId(1);
        request.setBranchId(2);
        request.setExpectedVersion(4L);
        request.setStatus("ARCHIVED");
        return request;
    }

    private Map<String, Object> product(long productId, long version, String lifecycle) {
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("productId", productId);
        product.put("version", version);
        product.put("lifecycleStatus", lifecycle);
        return product;
    }
}
