package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.InventoryWorkspace.InventorySort;
import com.example.valueinsoftbackend.Model.InventoryWorkspace.InventoryCatalogFilters;
import com.example.valueinsoftbackend.Model.Request.InventoryWorkspace.InventoryAnalysisRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryWorkspace.InventoryCatalogBrowseRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryWorkspace.InventoryQuickFindRequest;
import com.example.valueinsoftbackend.Model.Response.Inventory.InventoryApiConventionsResponse;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryV2ApiContractTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void publishesMachineReadableV2Conventions() {
        InventoryApiConventionsResponse response = new InventoryV2ContractController().conventions();

        assertEquals("2", response.version());
        assertEquals("/api/v2/inventory", response.basePath());
        assertEquals(1, response.pagination().firstPage());
        assertEquals(200, response.pagination().maximumPageSize());
        assertEquals("VALIDATION_FAILED", response.errors().standardCodes().get(400));
        assertEquals("INVENTORY_BALANCE_VERSION_CONFLICT", response.concurrency().conflictCode());
        assertEquals("IDEMPOTENCY_KEY_PAYLOAD_CONFLICT", response.idempotency().payloadConflictCode());
    }

    @Test
    void exposesV1AndV2PathsWithoutRemovingLegacyBehavior() {
        assertMapping(InventoryWorkspaceController.class, "/api/inventory", "/api/v2/inventory");
        assertMapping(
                InventoryAdjustmentController.class,
                "/api/inventory/adjustments",
                "/api/v2/inventory/adjustments"
        );
        assertMapping(
                InventoryDamageController.class,
                "/api/inventory/damages",
                "/api/v2/inventory/damages"
        );
        assertMapping(
                InventorySupplierReturnController.class,
                "/api/inventory/supplier-returns",
                "/api/v2/inventory/supplier-returns"
        );
        assertMapping(
                InventoryProductReceiptController.class,
                "/api/inventory/products",
                "/api/v2/inventory/products"
        );
    }

    @Test
    void validatesPaginationLimitsAndSortDirection() {
        InventoryCatalogBrowseRequest catalog = new InventoryCatalogBrowseRequest();
        catalog.setCompanyId(1);
        catalog.setBranchId(2);
        catalog.setPage(0);
        catalog.setPageSize(201);
        catalog.setSort(new InventorySort("updatedAt", "sideways"));

        InventoryAnalysisRequest analysis = new InventoryAnalysisRequest();
        analysis.setCompanyId(1);
        analysis.setBranchId(2);
        analysis.setPage(0);
        analysis.setPageSize(201);

        InventoryQuickFindRequest quickFind = new InventoryQuickFindRequest();
        quickFind.setCompanyId(1);
        quickFind.setBranchId(2);
        quickFind.setQuery("SKU-1");
        quickFind.setLimit(101);

        assertTrue(validator.validate(catalog).size() >= 3);
        assertTrue(validator.validate(analysis).size() >= 2);
        assertEquals(1, validator.validate(quickFind).size());
    }

    @Test
    void validatesGridSortAndCatalogFilterBounds() {
        InventoryCatalogFilters filters = new InventoryCatalogFilters();
        filters.setQuantityMin(-1);
        filters.setCreatedFrom("2026/07/28");
        filters.setStockState(new ArrayList<>(Collections.nCopies(11, "IN_STOCK")));

        InventoryCatalogBrowseRequest catalog = new InventoryCatalogBrowseRequest();
        catalog.setCompanyId(1);
        catalog.setBranchId(2);
        catalog.setSort(new InventorySort("databaseColumn", "asc"));
        catalog.setFilters(filters);

        assertTrue(validator.validate(catalog).size() >= 4);
    }

    private void assertMapping(Class<?> controllerType, String legacyPath, String v2Path) {
        RequestMapping mapping = controllerType.getAnnotation(RequestMapping.class);
        assertTrue(Arrays.asList(mapping.value()).contains(legacyPath));
        assertTrue(Arrays.asList(mapping.value()).contains(v2Path));
    }
}
