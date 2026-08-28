package com.example.valueinsoftbackend.Configuration;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionMemoryEnvelopeContractTest {

    @Test
    void dockerUsesTheApprovedAbsoluteMemoryEnvelope() throws IOException {
        String dockerfile = read("Dockerfile");

        assertTrue(dockerfile.contains("-XX:+UseContainerSupport"));
        assertTrue(dockerfile.contains("-Xmx640m"));
        assertTrue(dockerfile.contains("-XX:MaxDirectMemorySize=128m"));
        assertTrue(dockerfile.contains("-XX:+ExitOnOutOfMemoryError"));
        assertTrue(dockerfile.contains("-Djava.security.egd=file:/dev/./urandom"));
        assertFalse(dockerfile.contains("MaxRAMPercentage"));
        assertFalse(dockerfile.matches("(?s).*-Xms\\d+.*"));
    }

    @Test
    void productionKeepsTheFiveConnectionZeroIdleDatabaseEnvelope() throws IOException {
        String properties = read("src", "main", "resources", "application-prod.properties");

        assertTrue(properties.contains(
                "spring.datasource.hikari.maximum-pool-size=${SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE:5}"));
        assertTrue(properties.contains("spring.datasource.hikari.minimum-idle=0"));
        assertTrue(properties.contains("spring.datasource.hikari.keepalive-time=0"));
    }

    @Test
    void guardrailDefaultsMatchTheApprovedFiveShopEnvelope() throws IOException {
        String properties = read("src", "main", "resources", "application.properties");

        assertContains(properties,
                "vls.cache.local.maximum-entries-per-cache=${VLS_LOCAL_CACHE_MAX_ENTRIES_PER_CACHE:256}",
                "vls.security.login.rate-limit.maximum-keys=${VLS_LOGIN_RATE_LIMIT_MAX_KEYS:50000}",
                "vls.security.login.rate-limit.retention-seconds=${VLS_LOGIN_RATE_LIMIT_RETENTION_SECONDS:960}",
                "vls.heavy-operation.enabled=${VLS_HEAVY_OPERATION_ENABLED:true}",
                "vls.heavy-operation.active-limit=${VLS_HEAVY_OPERATION_ACTIVE_LIMIT:1}",
                "vls.heavy-operation.queue-limit=${VLS_HEAVY_OPERATION_QUEUE_LIMIT:2}",
                "vls.heavy-operation.wait-seconds=${VLS_HEAVY_OPERATION_WAIT_SECONDS:3}",
                "vls.heavy-operation.retry-after-seconds=${VLS_HEAVY_OPERATION_RETRY_AFTER_SECONDS:15}",
                "vls.heavy-operation.per-company-limit=${VLS_HEAVY_OPERATION_PER_COMPANY_LIMIT:1}");
    }

    @Test
    void everyNamedBulkEndpointRemainsInsideHeavyOperationAdmissionControl() throws IOException {
        assertContains(controller("posController", "ProductController.java"),
                "heavyOperations.stream(request.getCompanyId(), Operation.XLSX",
                "heavyOperations.stream(request.getCompanyId(), Operation.PDF");
        assertContains(controller("InventoryAuditController.java"),
                "heavyOperations.stream(request.getCompanyId(), Operation.XLSX",
                "heavyOperations.stream(request.getCompanyId(), Operation.PDF");
        assertContains(controller("DataVisualizationControllers", "DvSalesController.java"),
                "heavyOperations.stream(body.getCompanyId(), Operation.PDF");
        assertContains(controller("FinanceDailyCashClosingReportController.java"),
                "heavyOperations.stream(companyId, Operation.PDF");
        assertContains(controller("PayrollController.java"),
                "heavyOperations.execute(companyId, Operation.PDF");

        String imports = controller("InventoryProductImportController.java");
        assertContains(imports,
                "heavyOperations.execute(companyId, Operation.IMPORT",
                "heavyOperations.stream(companyId, Operation.CSV");

        String reports = read("src", "main", "java", "com", "example", "valueinsoftbackend",
                "reporting", "api", "ReportController.java");
        assertContains(reports,
                "Lease lease = heavyOperations.acquire(request.companyId(), operation)",
                "heavyOperations.stream(lease");
    }

    @Test
    void productImportValidationAndConfirmationRemainPageBounded() throws IOException {
        String validation = read("src", "main", "java", "com", "example", "valueinsoftbackend",
                "Service", "product", "ProductImportValidationService.java");
        String confirmation = read("src", "main", "java", "com", "example", "valueinsoftbackend",
                "Service", "product", "ProductImportConfirmService.java");

        assertTrue(validation.contains("VALIDATION_CHUNK_SIZE = 500"));
        assertTrue(validation.contains("parserService.parseInChunks"));
        assertFalse(validation.contains("parserService.parse(file)"));
        assertTrue(confirmation.contains("STANDARD_PAGE_SIZE = 500"));
        assertTrue(confirmation.contains("SERIALIZED_GROUP_PAGE_SIZE = 250"));
        assertTrue(confirmation.contains("MAX_SERIALIZED_GROUP_SIZE = 500"));
        assertTrue(confirmation.contains("eligibleStandardRowsAfter"));
        assertTrue(confirmation.contains("eligibleSerializedGroupsAfterRowNumber"));
        assertFalse(confirmation.contains("eligibleRowsForImport("));
    }

    private String controller(String... path) throws IOException {
        String[] full = new String[path.length + 7];
        String[] prefix = {"src", "main", "java", "com", "example", "valueinsoftbackend", "Controller"};
        System.arraycopy(prefix, 0, full, 0, prefix.length);
        System.arraycopy(path, 0, full, prefix.length, path.length);
        return Files.readString(Path.of(full[0], java.util.Arrays.copyOfRange(full, 1, full.length)));
    }

    private void assertContains(String source, String... markers) {
        for (String marker : markers) {
            assertTrue(source.contains(marker), "Missing heavy-operation guard: " + marker);
        }
    }

    private String read(String first, String... more) throws IOException {
        return Files.readString(Path.of(first, more));
    }
}
