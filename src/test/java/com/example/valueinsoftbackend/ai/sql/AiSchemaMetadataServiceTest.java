package com.example.valueinsoftbackend.ai.sql;

import com.example.valueinsoftbackend.ai.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class AiSchemaMetadataServiceTest {

    @Test
    void schemaCacheCannotGrowWithTenantKeyCardinality() {
        AiProperties properties = new AiProperties();
        properties.setCacheTtlMinutes(30);
        AiSchemaMetadataService service = new AiSchemaMetadataService(
                mock(JdbcTemplate.class),
                properties,
                4);

        for (long companyId = 1; companyId <= 1_000; companyId++) {
            service.compactPromptCatalog(companyId, companyId, "inventory");
        }

        assertTrue(service.cachedSchemaCount() <= 4);
    }
}
