package com.example.valueinsoftbackend.Configuration;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeDdlRetirementTest {

    @Test
    void productImportRepositoryDoesNotCreateTenantTablesAtRequestTime() throws Exception {
        String source = Files.readString(Path.of("src", "main", "java", "com", "example",
                "valueinsoftbackend", "DatabaseRequests", "InventoryImport", "ProductImportRepository.java"));

        assertFalse(source.contains("create_inventory_product_import_tables_for_tenant"));
        assertFalse(source.contains("ensureImportTables"));
        assertFalse(source.contains("importTablesReady"));
    }

    @Test
    void loyaltyRuntimeDdlIsExplicitlyLimitedToH2Tests() throws Exception {
        String source = Files.readString(Path.of("src", "main", "java", "com", "example",
                "valueinsoftbackend", "loyalty", "repository", "LoyaltyRepository.java"));
        int guard = source.indexOf("if (!isH2)");
        int firstDdlExecution = source.indexOf("execute(createConfigSql", guard);

        assertTrue(guard >= 0, "Loyalty DDL must have an explicit non-H2 return guard");
        assertTrue(firstDdlExecution > guard, "Any retained DDL must be after the H2-only guard");
        assertFalse(source.contains("readyTenants"));
    }

    @Test
    void supplierRepositoryDoesNotRepairSchemaAtRequestTime() throws Exception {
        String source = Files.readString(Path.of("src", "main", "java", "com", "example",
                "valueinsoftbackend", "DatabaseRequests", "DbSupplier.java"));

        assertFalse(source.contains("ensureSupplierLifecycleColumns"));
        assertFalse(source.contains("ALTER TABLE"));
        assertFalse(source.contains("CREATE INDEX"));
    }

    @Test
    void expenseRepositoryDoesNotRepairSchemaAtRequestTime() throws Exception {
        String source = Files.readString(Path.of("src", "main", "java", "com", "example",
                "valueinsoftbackend", "DatabaseRequests", "DbPOS", "DbExpenses.java"));

        assertFalse(source.contains("provisionExpenseTables"));
        assertFalse(source.contains("CREATE TABLE"));
        assertFalse(source.contains("ALTER TABLE"));
        assertFalse(source.contains("OWNER to postgres"));
    }
}
