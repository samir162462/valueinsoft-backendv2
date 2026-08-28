package com.example.valueinsoftbackend.Config;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Rejects production startup when a deployment relies on unsafe defaults or
 * incomplete credentials. Error messages name configuration keys only; secret
 * values are never included in logs or exceptions.
 */
@Component
@Profile("prod")
public final class ProductionConfigurationValidator implements SmartInitializingSingleton {

    private static final int MINIMUM_JWT_SECRET_LENGTH = 32;

    private final Environment environment;

    public ProductionConfigurationValidator(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterSingletonsInstantiated() {
        validate();
    }

    void validate() {
        List<String> errors = new ArrayList<>();

        requirePostgresDataSource(errors);
        requireSecret(errors, "spring.datasource.username", 1);
        requireSecret(errors, "spring.datasource.password", 1);
        requireSecret(errors, "vls.jwt.secret", MINIMUM_JWT_SECRET_LENGTH);
        validateCors(errors);
        validateFlyway(errors);
        validateHealthAndShutdown(errors);
        validateApiDocumentation(errors);
        validateObjectStorage(errors);
        validateBillingProvider(errors);
        validateAi(errors);
        validateGuardedFeature(
                errors,
                "valueinsoft.pos.offline.admin.posting-enabled",
                "vls.production.allow-offline-admin-posting"
        );

        if (!errors.isEmpty()) {
            throw new IllegalStateException(
                    "Unsafe production configuration; startup refused:\n - " + String.join("\n - ", errors)
            );
        }
    }

    private void requirePostgresDataSource(List<String> errors) {
        String url = value("spring.datasource.url");
        if (url.isEmpty() || !url.startsWith("jdbc:postgresql://")) {
            errors.add("spring.datasource.url must be a non-empty PostgreSQL JDBC URL");
        }
    }

    private void validateCors(List<String> errors) {
        String configuredOrigins = value("vls.cors.allowed-origins");
        if (configuredOrigins.isEmpty()) {
            errors.add("vls.cors.allowed-origins must contain an explicit HTTPS allowlist");
            return;
        }

        Arrays.stream(configuredOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .forEach(origin -> validateProductionOrigin(errors, origin));
    }

    private void validateProductionOrigin(List<String> errors, String origin) {
        try {
            URI uri = URI.create(origin);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean rootPath = uri.getPath() == null || uri.getPath().isEmpty() || "/".equals(uri.getPath());
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || host.isEmpty()
                    || host.equals("localhost")
                    || host.equals("127.0.0.1")
                    || host.equals("::1")
                    || !rootPath
                    || uri.getQuery() != null
                    || uri.getFragment() != null
                    || uri.getUserInfo() != null) {
                errors.add("vls.cors.allowed-origins contains a non-production origin");
            }
        } catch (IllegalArgumentException exception) {
            errors.add("vls.cors.allowed-origins contains an invalid origin");
        }
    }

    private void validateFlyway(List<String> errors) {
        requireBoolean(errors, "spring.flyway.enabled", true);
        requireBoolean(errors, "spring.flyway.validate-on-migrate", true);
        requireBoolean(errors, "spring.flyway.clean-disabled", true);
        requireBoolean(errors, "spring.flyway.baseline-on-migrate", false);
        requireBoolean(errors, "vls.flyway.repair-on-migrate", false);
        requireBoolean(errors, "vls.schema-compatibility.enabled", false);
    }

    private void validateApiDocumentation(List<String> errors) {
        validateGuardedFeature(
                errors,
                "springdoc.api-docs.enabled",
                "vls.production.allow-public-api-docs"
        );
        validateGuardedFeature(
                errors,
                "springdoc.swagger-ui.enabled",
                "vls.production.allow-public-api-docs"
        );
    }

    private void validateHealthAndShutdown(List<String> errors) {
        requireBoolean(errors, "management.endpoint.health.probes.enabled", true);
        requireBoolean(errors, "management.endpoint.health.probes.add-additional-paths", true);
        requireBoolean(errors, "management.health.db.enabled", false);
        requireBoolean(errors, "vls.database.quiet-hours.enabled", true);
        requireContains(errors, "management.endpoint.health.group.liveness.include", "livenessState");
        requireContains(errors, "management.endpoint.health.group.readiness.include", "readinessState");
        requireExcludes(errors, "management.endpoint.health.group.readiness.include", "db");
        if (!"graceful".equalsIgnoreCase(value("server.shutdown"))) {
            errors.add("server.shutdown must be graceful in production");
        }
    }

    private void validateObjectStorage(List<String> errors) {
        requireHttpsUrl(errors, "vls.s3.endpoint");
        requireSecret(errors, "vls.s3.region", 1);
        requireSecret(errors, "vls.s3.access-key", 1);
        requireSecret(errors, "vls.s3.secret-key", 1);
        requireSecret(errors, "vls.s3.bucket-name", 1);
    }

    private void validateBillingProvider(List<String> errors) {
        String provider = value("vls.billing.payment-provider").toLowerCase(Locale.ROOT);
        switch (provider) {
            case "paymob" -> {
                requireHttpsUrl(errors, "vls.paymob.base-url");
                requireSecret(errors, "vls.paymob.auth-token", 1);
                requireSecret(errors, "vls.paymob.hmac-secret", 1);
                requirePositiveInteger(errors, "vls.paymob.card-integration-id");
                requirePositiveInteger(errors, "vls.paymob.card-iframe-id");
            }
            case "fawrypay", "fawry" -> {
                requireHttpsUrl(errors, "vls.fawrypay.base-url");
                if (value("vls.fawrypay.base-url").toLowerCase(Locale.ROOT).contains("staging")) {
                    errors.add("vls.fawrypay.base-url must not use the staging provider in production");
                }
                requireSecret(errors, "vls.fawrypay.merchant-code", 1);
                requireSecret(errors, "vls.fawrypay.secure-hash-key", 1);
                requireHttpsUrl(errors, "vls.fawrypay.return-url");
                requireHttpsUrl(errors, "vls.fawrypay.webhook-url");
            }
            case "" -> errors.add("vls.billing.payment-provider must be explicitly configured");
            case "mock" -> errors.add("vls.billing.payment-provider must not use mock in production");
            default -> errors.add("vls.billing.payment-provider is unsupported");
        }
    }

    private void validateAi(List<String> errors) {
        validateGuardedFeature(
                errors,
                "vls.ai.sql-agent.enabled",
                "vls.production.allow-ai-sql-agent"
        );
        validateGuardedFeature(
                errors,
                "vls.ai.write-actions.enabled",
                "vls.production.allow-ai-write-actions"
        );

        if (!booleanValue("vls.ai.enabled", false)) {
            return;
        }

        String provider = value("vls.ai.provider").toLowerCase(Locale.ROOT);
        if (provider.equals("deepseek")) {
            requireSecret(errors, "vls.ai.deepseek.api-key", 1);
        } else if (provider.equals("gemini") || provider.equals("google") || provider.equals("google-genai")) {
            requireSecret(errors, "spring.ai.google.genai.api-key", 1);
        } else {
            errors.add("vls.ai.provider is unsupported while vls.ai.enabled=true");
        }

        if (booleanValue("vls.ai.embedding.enabled", false)) {
            requireSecret(errors, "vls.ai.embedding.google.api-key", 1);
        }
    }

    private void validateGuardedFeature(List<String> errors, String featureKey, String approvalKey) {
        if (booleanValue(featureKey, false) && !booleanValue(approvalKey, false)) {
            errors.add(featureKey + " requires explicit risk acceptance through " + approvalKey);
        }
    }

    private void requireBoolean(List<String> errors, String key, boolean expected) {
        if (booleanValue(key, !expected) != expected) {
            errors.add(key + " must be " + expected + " in production");
        }
    }

    private void requirePositiveInteger(List<String> errors, String key) {
        String configured = value(key);
        try {
            if (Integer.parseInt(configured) <= 0) {
                errors.add(key + " must be a positive integer");
            }
        } catch (NumberFormatException exception) {
            errors.add(key + " must be a positive integer");
        }
    }

    private void requireHttpsUrl(List<String> errors, String key) {
        String configured = value(key);
        try {
            URI uri = URI.create(configured);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                errors.add(key + " must be a valid HTTPS URL");
            }
        } catch (IllegalArgumentException exception) {
            errors.add(key + " must be a valid HTTPS URL");
        }
    }

    private void requireContains(List<String> errors, String key, String requiredValue) {
        boolean present = Arrays.stream(value(key).split(","))
                .map(String::trim)
                .anyMatch(requiredValue::equals);
        if (!present) {
            errors.add(key + " must include " + requiredValue);
        }
    }

    private void requireExcludes(List<String> errors, String key, String excludedValue) {
        boolean present = Arrays.stream(value(key).split(","))
                .map(String::trim)
                .anyMatch(excludedValue::equals);
        if (present) {
            errors.add(key + " must not include " + excludedValue);
        }
    }

    private void requireSecret(List<String> errors, String key, int minimumLength) {
        String configured = value(key);
        if (configured.length() < minimumLength || configured.contains("${")) {
            errors.add(key + " must be explicitly configured");
        }
    }

    private boolean booleanValue(String key, boolean defaultValue) {
        return environment.getProperty(key, Boolean.class, defaultValue);
    }

    private String value(String key) {
        String configured = environment.getProperty(key);
        return configured == null ? "" : configured.trim();
    }
}
