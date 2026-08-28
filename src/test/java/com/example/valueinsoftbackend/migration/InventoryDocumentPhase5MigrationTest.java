package com.example.valueinsoftbackend.migration;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryDocumentPhase5MigrationTest {

    @Test
    void phase5MigrationCreatesTenantSafeDocumentLifecycleFoundation() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V188__inventory_document_lifecycle_foundation.sql"
        );
        assertTrue(migration.exists());

        String sql = new String(
                migration.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
        ).toUpperCase();

        for (String table : List.of(
                "INVENTORY_DOCUMENT",
                "INVENTORY_DOCUMENT_LINE",
                "INVENTORY_DOCUMENT_ATTACHMENT",
                "INVENTORY_DOCUMENT_APPROVAL",
                "INVENTORY_DOCUMENT_ACTIVITY",
                "INVENTORY_DOCUMENT_COMMAND",
                "INVENTORY_DOCUMENT_NUMBER_SEQUENCE",
                "INVENTORY_DOCUMENT_FINANCE_OUTBOX")) {
            assertTrue(sql.contains(table), "Missing Phase 5 table " + table);
        }

        for (String type : List.of(
                "RECEIPT", "DELIVERY", "INTERNAL_TRANSFER", "ADJUSTMENT",
                "COUNT_ADJUSTMENT", "DAMAGE_SCRAP", "SUPPLIER_RETURN", "CUSTOMER_RETURN")) {
            assertTrue(sql.contains("''" + type + "''"), "Missing document type " + type);
        }

        for (String status : List.of(
                "DRAFT", "PENDING_APPROVAL", "APPROVED", "IN_PROGRESS",
                "COMPLETED", "CANCELLED", "REVERSED")) {
            assertTrue(sql.contains("''" + status + "''"), "Missing document status " + status);
        }

        assertTrue(sql.contains("ENSURE_INVENTORY_DOCUMENT_LIFECYCLE_FOR_TENANT"));
        assertTrue(sql.contains("APPROVAL_REQUIRED BOOLEAN NOT NULL"));
        assertTrue(sql.contains("SOURCE_BRANCH_ID = BRANCH_ID"));
        assertTrue(sql.contains("SOURCE_BRANCH_ID IS NULL"));
        assertTrue(sql.contains("DESTINATION_BRANCH_ID IS NULL"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_SNAPSHOT_STATUS_CK"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_VALIDATE_LIFECYCLE"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_LIFECYCLE_GUARD"));
        assertTrue(sql.contains("MUST BE INSERTED AS DRAFT"));
        assertTrue(sql.contains("INVALID INVENTORY DOCUMENT TRANSITION"));
        assertTrue(sql.contains("A COMPLETED LINKED REVERSAL IS REQUIRED"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_PARTY_CK"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_REVERSAL_SELF_CK"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_LINE_COMPLETION_GUARD"));
        assertTrue(sql.contains("OLD.DOCUMENT_ID"));
        assertTrue(sql.contains("NEW.DOCUMENT_ID"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_APPEND_ONLY"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_PHASE5_DRIFT"));
        assertTrue(sql.contains("'TENANT_SCHEMA'::TEXT"));
        assertTrue(sql.contains("'INVENTORY_PRODUCT'"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_COMMAND_IDEMPOTENCY"));
        assertTrue(sql.contains("INVENTORY_DOCUMENT_BROWSE"));
        assertTrue(sql.contains("MISSING CRITICAL COLUMN"));
        assertTrue(sql.contains("MISSING CRITICAL CONSTRAINT"));
        assertTrue(sql.contains("MISSING CRITICAL INDEX"));
        assertTrue(sql.contains("MISSING CRITICAL TRIGGER"));
        assertTrue(sql.contains("INVENTORY.OPERATION.APPROVE"));
        assertFalse(sql.contains(" FLOAT"), "Inventory quantities and cost must not use FLOAT");
        assertFalse(sql.contains(" REAL"), "Inventory quantities and cost must not use REAL");
        assertFalse(sql.contains("WAREHOUSE_ID"), "Phase 5 remains branch-based");
        assertFalse(sql.contains("SOURCE_LOCATION_ID"), "Phase 5 remains branch-based");
        assertFalse(sql.contains("DESTINATION_LOCATION_ID"), "Phase 5 remains branch-based");
    }
}
