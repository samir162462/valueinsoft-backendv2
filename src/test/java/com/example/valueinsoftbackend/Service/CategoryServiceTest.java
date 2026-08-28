package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosCategory;
import com.example.valueinsoftbackend.util.CustomPair;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CategoryServiceTest {

    private DbPosCategory dbPosCategory;
    private BusinessPackageCatalogService businessPackageCatalogService;
    private CategoryService categoryService;

    @BeforeEach
    void setUp() {
        dbPosCategory = Mockito.mock(DbPosCategory.class);
        businessPackageCatalogService = Mockito.mock(BusinessPackageCatalogService.class);
        categoryService = new CategoryService(dbPosCategory, new ObjectMapper(), businessPackageCatalogService);
    }

    @Test
    void getCategoriesJsonSupportsLegacyObjectPayload() {
        when(dbPosCategory.getCategoryJson(eq(1074), eq(1095)))
                .thenReturn("{\"Mobiles\":[\"iPhone\",\"Samsung\"],\"Accessories\":[\"Case\"]}");

        ArrayList<CustomPair> result = categoryService.getCategoriesJson(1095, 1074);

        assertEquals(2, result.size());
        assertEquals("Mobiles", result.get(0).getKey());
        assertEquals("iPhone", result.get(0).getValue().get(0));
        assertEquals("Accessories", result.get(1).getKey());
    }

    @Test
    void getCategoriesJsonSupportsArrayOfCategoryObjects() {
        when(dbPosCategory.getCategoryJson(eq(1074), eq(1095)))
                .thenReturn("[{\"Mobiles\":[\"iPhone\",\"Samsung\"]},{\"Accessories\":[\"Case\",\"Charger\"]}]");

        ArrayList<CustomPair> result = categoryService.getCategoriesJson(1095, 1074);

        assertEquals(2, result.size());
        assertEquals("Mobiles", result.get(0).getKey());
        assertEquals(2, result.get(0).getValue().size());
        assertEquals("Accessories", result.get(1).getKey());
        assertEquals("Charger", result.get(1).getValue().get(1));
    }

    @Test
    void getCategoriesJsonSupportsKeyValuePairPayload() {
        when(dbPosCategory.getCategoryJson(eq(1074), eq(1095)))
                .thenReturn("[{\"key\":\"Mobiles\",\"value\":[\"iPhone\"]},{\"key\":\"Accessories\",\"value\":\"[Case, Charger]\"}]");

        ArrayList<CustomPair> result = categoryService.getCategoriesJson(1095, 1074);

        assertEquals(2, result.size());
        assertEquals("Mobiles", result.get(0).getKey());
        assertEquals("iPhone", result.get(0).getValue().get(0));
        assertEquals("Accessories", result.get(1).getKey());
        assertEquals("Charger", result.get(1).getValue().get(1));
    }

    @Test
    void getCategoriesJsonFlatInjectsMissingProducts() {
        when(dbPosCategory.getCategoryJson(eq(1074), eq(1095)))
                .thenReturn("{\"categoryData\":{\"categoryData\":[{\"key\":\"Iphone\",\"value\":[\"Iphone 17\"]}]}}");

        java.util.Map<String, java.util.List<String>> activeProducts = new java.util.HashMap<>();
        activeProducts.put("MOBILE", java.util.List.of("Iphone 17", "Iphone 17 Blue 256"));
        when(dbPosCategory.getActiveProductsGroupedByBusinessLine(eq(1095), eq(1074)))
                .thenReturn(activeProducts);

        String resultJson = categoryService.getCategoriesJsonFlat(1095, 1074);

        // Result should contain "Iphone 17 Blue 256" under "Iphone"
        org.junit.jupiter.api.Assertions.assertTrue(resultJson.contains("Iphone 17 Blue 256"));
        org.junit.jupiter.api.Assertions.assertTrue(resultJson.contains("Iphone"));
    }

    @Test
    void getCategoriesJsonFlatKeepsVersionTwoPackageSnapshotUnchanged() {
        String payload = "{\"schemaVersion\":2,\"source\":{\"packageId\":\"car_workshop\",\"packageConfigVersion\":\"v2\"},\"customized\":false,\"groups\":[],\"categoryData\":[]}";
        when(dbPosCategory.getCategoryJson(eq(1074), eq(1095))).thenReturn(payload);

        String resultJson = categoryService.getCategoriesJsonFlat(1095, 1074);

        assertEquals(payload, resultJson);
        verify(dbPosCategory, never()).getActiveProductsGroupedByBusinessLine(1095, 1074);
    }
}
