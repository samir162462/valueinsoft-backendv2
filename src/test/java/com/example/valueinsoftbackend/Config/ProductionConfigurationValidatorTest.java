package com.example.valueinsoftbackend.Config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionConfigurationValidatorTest {

    @Test
    void acceptsExplicitSafeProductionConfiguration() {
        ProductionConfigurationValidator validator = new ProductionConfigurationValidator(validEnvironment());

        assertDoesNotThrow(validator::validate);
    }

    @Test
    void rejectsUnsafeProductionDefaultsWithoutEchoingSecrets() {
        MockEnvironment environment = validEnvironment()
                .withProperty("spring.flyway.baseline-on-migrate", "true")
                .withProperty("vls.cors.allowed-origins", "http://localhost:3000")
                .withProperty("vls.billing.payment-provider", "mock")
                .withProperty("vls.ai.sql-agent.enabled", "true")
                .withProperty("vls.jwt.secret", "short-secret-value");

        IllegalStateException exception = assertThrows(
                IllegalStateException.class,
                () -> new ProductionConfigurationValidator(environment).validate()
        );

        assertTrue(exception.getMessage().contains("spring.flyway.baseline-on-migrate"));
        assertTrue(exception.getMessage().contains("vls.cors.allowed-origins"));
        assertTrue(exception.getMessage().contains("vls.billing.payment-provider"));
        assertTrue(exception.getMessage().contains("vls.production.allow-ai-sql-agent"));
        assertTrue(exception.getMessage().contains("vls.jwt.secret"));
        assertTrue(!exception.getMessage().contains("short-secret-value"));
    }

    private MockEnvironment validEnvironment() {
        return new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://db.internal:5432/valueinsoft")
                .withProperty("spring.datasource.username", "valueinsoft")
                .withProperty("spring.datasource.password", "database-secret")
                .withProperty("vls.jwt.secret", "0123456789abcdef0123456789abcdef0123456789abcdef")
                .withProperty("vls.cors.allowed-origins", "https://admin.valueinsoft.com,https://app.valueinsoft.com")
                .withProperty("spring.flyway.enabled", "true")
                .withProperty("spring.flyway.validate-on-migrate", "true")
                .withProperty("spring.flyway.clean-disabled", "true")
                .withProperty("spring.flyway.baseline-on-migrate", "false")
                .withProperty("vls.flyway.repair-on-migrate", "false")
                .withProperty("vls.schema-compatibility.enabled", "false")
                .withProperty("management.endpoint.health.probes.enabled", "true")
                .withProperty("management.endpoint.health.probes.add-additional-paths", "true")
                .withProperty("management.endpoint.health.group.liveness.include", "livenessState,ping")
                .withProperty("management.endpoint.health.group.readiness.include", "readinessState")
                .withProperty("management.health.db.enabled", "false")
                .withProperty("vls.database.quiet-hours.enabled", "true")
                .withProperty("server.shutdown", "graceful")
                .withProperty("springdoc.api-docs.enabled", "false")
                .withProperty("springdoc.swagger-ui.enabled", "false")
                .withProperty("vls.s3.endpoint", "https://objects.valueinsoft.com")
                .withProperty("vls.s3.region", "auto")
                .withProperty("vls.s3.access-key", "storage-access")
                .withProperty("vls.s3.secret-key", "storage-secret")
                .withProperty("vls.s3.bucket-name", "valueinsoft-production")
                .withProperty("vls.billing.payment-provider", "paymob")
                .withProperty("vls.paymob.base-url", "https://accept.paymob.com")
                .withProperty("vls.paymob.auth-token", "paymob-auth")
                .withProperty("vls.paymob.hmac-secret", "paymob-hmac")
                .withProperty("vls.paymob.card-integration-id", "100")
                .withProperty("vls.paymob.card-iframe-id", "200")
                .withProperty("vls.ai.enabled", "false")
                .withProperty("vls.ai.sql-agent.enabled", "false")
                .withProperty("vls.ai.write-actions.enabled", "false")
                .withProperty("valueinsoft.pos.offline.admin.posting-enabled", "false");
    }
}
