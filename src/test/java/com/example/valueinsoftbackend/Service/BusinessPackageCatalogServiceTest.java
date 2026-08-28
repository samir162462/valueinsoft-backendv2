package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbBusinessPackages;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanyTemplates;
import com.example.valueinsoftbackend.DatabaseRequests.DbConfigurationAdmin;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosCategory;
import com.example.valueinsoftbackend.DatabaseRequests.DbTenants;
import com.example.valueinsoftbackend.Model.Configuration.BusinessPackageCategoryConfig;
import com.example.valueinsoftbackend.Model.Configuration.BusinessPackageConfig;
import com.example.valueinsoftbackend.Model.Configuration.BusinessPackageGroupConfig;
import com.example.valueinsoftbackend.Model.Configuration.BusinessPackageSubcategoryConfig;
import com.example.valueinsoftbackend.Model.Configuration.TenantConfig;
import com.example.valueinsoftbackend.Service.platform.PlatformAuthorizationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BusinessPackageCatalogServiceTest {

    @Test
    void provisionedCategorySnapshotRecordsPackageProvenance() throws Exception {
        DbBusinessPackages packages = mock(DbBusinessPackages.class);
        DbTenants tenants = mock(DbTenants.class);
        DbPosCategory categories = mock(DbPosCategory.class);
        ObjectMapper objectMapper = new ObjectMapper();
        BusinessPackageCatalogService service = new BusinessPackageCatalogService(
                mock(PlatformAuthorizationService.class),
                packages,
                mock(DbCompanyTemplates.class),
                mock(DbConfigurationAdmin.class),
                tenants,
                mock(DbBranch.class),
                categories,
                objectMapper
        );

        TenantConfig tenant = new TenantConfig();
        tenant.setBusinessPackageId("car_workshop");
        when(tenants.getTenantById(1095)).thenReturn(tenant);
        when(categories.getCategoryJson(1074, 1095)).thenReturn(null);

        BusinessPackageConfig root = new BusinessPackageConfig();
        root.setPackageId("car_workshop");
        root.setConfigVersion("v2");
        when(packages.getBusinessPackage("car_workshop")).thenReturn(root);

        BusinessPackageGroupConfig group = new BusinessPackageGroupConfig(1L, "parts", "Parts", "active", 10, new ArrayList<>());
        BusinessPackageCategoryConfig category = new BusinessPackageCategoryConfig(2L, "engine", "Engine Parts", "active", 10, new ArrayList<>());
        BusinessPackageSubcategoryConfig subcategory = new BusinessPackageSubcategoryConfig(3L, "filters", "Filters", "active", 10);
        when(packages.getGroups("car_workshop")).thenReturn(List.of(group));
        when(packages.getCategories("car_workshop")).thenReturn(List.of(category));
        when(packages.getSubcategories("car_workshop")).thenReturn(List.of(subcategory));
        when(categories.saveCategoryJson(org.mockito.ArgumentMatchers.eq(1095), org.mockito.ArgumentMatchers.eq(1074), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(1);

        assertTrue(service.provisionBranchCategoriesIfMissing(1095, 1074));

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(categories).saveCategoryJson(org.mockito.ArgumentMatchers.eq(1095), org.mockito.ArgumentMatchers.eq(1074), payloadCaptor.capture());
        JsonNode payload = objectMapper.readTree(payloadCaptor.getValue());
        assertEquals(2, payload.path("schemaVersion").asInt());
        assertEquals("car_workshop", payload.path("source").path("packageId").asText());
        assertEquals("v2", payload.path("source").path("packageConfigVersion").asText());
        assertFalse(payload.path("customized").asBoolean(true));
        assertFalse(payload.path("source").path("seededAt").asText().isBlank());
    }
}
