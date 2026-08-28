package com.example.valueinsoftbackend.migration;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryCatalogPhase3MigrationTest {

    @Test
    void phase3MigrationOwnsAggregateTablesProvisioningAndArchiveGuard() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V186__inventory_catalog_phase3.sql"
        );
        assertTrue(migration.exists());

        String sql = new String(
                migration.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
        ).toUpperCase();

        assertTrue(sql.contains("ENSURE_INVENTORY_CATALOG_PHASE3_FOR_TENANT"));
        assertTrue(sql.contains("INVENTORY_BRAND"));
        assertTrue(sql.contains("INVENTORY_TAG"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_UOM_OPTION"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_BARCODE"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_ATTACHMENT"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_RELATION"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_COMPONENT"));
        assertTrue(sql.contains("INVENTORY_CATALOG_AUDIT"));
        assertTrue(sql.contains("INVENTORY_CATALOG_ARCHIVE_GUARD"));
        assertTrue(sql.contains("FORCE-WITH-STOCK WORKFLOW"));
        assertFalse(sql.contains(" FLOAT"), "Catalog money and conversion data must not use FLOAT");
        assertFalse(sql.contains(" REAL"), "Catalog money and conversion data must not use REAL");
    }

    @Test
    void phase3HardeningMigrationProtectsBarcodeAndPrimaryImageUniqueness() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V187__inventory_catalog_phase3_hardening.sql"
        );
        assertTrue(migration.exists());
        String sql = new String(
                migration.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
        ).toUpperCase();
        assertTrue(sql.contains("ENSURE_INVENTORY_CATALOG_PHASE3_HARDENING_FOR_TENANT"));
        assertTrue(sql.contains("LOWER(BARCODE)"));
        assertTrue(sql.contains("ATTACHMENT_TYPE = ''IMAGE'' AND IS_PRIMARY"));
    }
}
