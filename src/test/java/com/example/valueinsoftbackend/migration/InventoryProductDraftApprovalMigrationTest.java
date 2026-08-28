package com.example.valueinsoftbackend.migration;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryProductDraftApprovalMigrationTest {
    @Test
    void v191CreatesTenantSafeMakerCheckerFoundation() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V191__inventory_product_draft_approval.sql");
        assertTrue(migration.exists());
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                .toUpperCase();

        for (String table : List.of("INVENTORY_PRODUCT_DRAFT", "INVENTORY_PRODUCT_DRAFT_IDENTIFIER",
                "INVENTORY_PRODUCT_DRAFT_ACTIVITY", "INVENTORY_PRODUCT_DRAFT_COMMAND",
                "INVENTORY_DRAFT_POLICY_AUDIT", "INVENTORY_DOCUMENT_PRODUCT_DRAFT",
                "INVENTORY_PRODUCT_DRAFT_RECEIPT_DETAIL", "INVENTORY_PRODUCT_DRAFT_SERIAL",
                "INVENTORY_PRODUCT_DRAFT_IMPORT_ITEM")) {
            assertTrue(sql.contains(table), "Missing maker-checker table " + table);
        }
        for (String kind : List.of("CATALOG_PRODUCT", "PRODUCT_RECEIPT_NEW",
                "PRODUCT_RECEIPT_EXISTING", "PRODUCT_IMPORT")) {
            assertTrue(sql.contains("''" + kind + "''"), "Missing draft kind " + kind);
        }
        for (String capability : List.of("INVENTORY.DRAFT.READ", "INVENTORY.DRAFT.CREATE",
                "INVENTORY.DRAFT.EDIT", "INVENTORY.DRAFT.SUBMIT", "INVENTORY.DRAFT.CANCEL",
                "INVENTORY.DRAFT.APPROVE", "INVENTORY.DRAFT.REJECT",
                "INVENTORY.DRAFT.POLICY.MANAGE")) {
            assertTrue(sql.contains(capability), "Missing capability " + capability);
        }

        assertTrue(sql.contains("INVENTORY.RECEIPTWORKFLOWMODE"));
        assertTrue(sql.contains("MAKER_CHECKER"));
        assertTrue(sql.contains("DIRECT_POST"));
        assertTrue(sql.contains("UNIQUE (COMPANY_ID, DRAFT_ID)"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_DRAFT_APPROVAL_DRIFT"));
        assertTrue(sql.contains("ENSURE_INVENTORY_PRODUCT_DRAFT_APPROVAL_FOR_TENANT"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_DRAFT_GUARD"));
        assertTrue(sql.contains("TERMINAL INVENTORY PRODUCT DRAFTS ARE IMMUTABLE"));
        assertTrue(sql.contains("SUBMITTED INVENTORY PRODUCT DRAFT CONTENT IS IMMUTABLE"));
        assertTrue(sql.contains("REQUIRE A DISTINCT APPROVER"));
        assertTrue(sql.contains("BEFORE UPDATE OR DELETE"));
        assertTrue(sql.contains("REFERENCES PUBLIC.USERS (ID)"));
        assertFalse(sql.contains(" FLOAT"));
        assertFalse(sql.contains(" REAL"));
    }
}
