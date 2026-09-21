package com.example.valueinsoftbackend.Config;

import com.example.valueinsoftbackend.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Builds the authoritative runtime endpoint inventory from Spring MVC's
 * effective mappings. Ownership is initially convention-derived and explicitly
 * marked pending until each operation is confirmed in the ownership matrix.
 */
@TestPropertySource(properties = {
        "vls.ai.enabled=true",
        "valueinsoft.notification.enabled=true",
        "valueinsoft.notification.control.module=false",
        "valueinsoft.notification.control.publish=false"
})
class EndpointInventoryContractTest extends AbstractIntegrationTest {

    private static final Path OUTPUT = Path.of("target", "production-readiness", "endpoint-inventory.json");
    private static final Path BASELINE = Path.of(
            "src", "test", "resources", "contracts", "endpoint-inventory-v1.json"
    );
    private static final String UPDATE_PROPERTY = "vls.endpoint-contract.update";

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void exportsEveryApplicationEndpointWithAnOwnerCandidate() throws IOException {
        List<EndpointContract> endpoints = new ArrayList<>();

        handlerMapping.getHandlerMethods().forEach((mapping, handler) -> {
            if (!handler.getBeanType().getName().startsWith("com.example.valueinsoftbackend")) {
                return;
            }
            Set<String> paths = mapping.getPatternValues();
            Set<RequestMethod> requestMethods = mapping.getMethodsCondition().getMethods();
            List<String> methods = requestMethods.isEmpty()
                    ? List.of("ANY")
                    : requestMethods.stream().map(RequestMethod::name).sorted().toList();

            for (String path : paths) {
                for (String method : methods) {
                    Ownership ownership = classify(path, handler);
                    endpoints.add(new EndpointContract(
                            operationId(handler, method, path),
                            method,
                            path,
                            handler.getBeanType().getName(),
                            handler.getMethod().getName(),
                            ownership.consumerType(),
                            ownership.ownerCandidate(),
                            ownership.dataScope(),
                            authorization(path, handler, ownership),
                            ownership.ownershipBasis(),
                            ownership.reviewStatus(),
                            ownership.lifecycle()
                    ));
                }
            }
        });

        endpoints.sort(Comparator
                .comparing(EndpointContract::path)
                .thenComparing(EndpointContract::httpMethod)
                .thenComparing(EndpointContract::handlerClass)
                .thenComparing(EndpointContract::handlerMethod));

        assertFalse(endpoints.isEmpty(), "The runtime endpoint inventory must not be empty");
        assertUniqueRoutes(endpoints);
        assertTrue(
                endpoints.stream().noneMatch(endpoint -> endpoint.consumerType().isBlank()
                        || endpoint.ownerCandidate().isBlank()
                        || endpoint.dataScope().isBlank()
                        || endpoint.lifecycle().isBlank()),
                "Every endpoint must have ownership, scope, and lifecycle metadata"
        );
        assertTrue(
                endpoints.stream()
                        .filter(endpoint -> "EXPLICIT_CODE_METADATA".equals(endpoint.ownershipBasis()))
                        .allMatch(endpoint -> endpoint.authorization().startsWith("CAPABILITY:")
                                || "PUBLIC".equals(endpoint.consumerType())
                                || "WEBHOOK".equals(endpoint.consumerType())
                                || "INTERNAL".equals(endpoint.consumerType())),
                "Reviewed UI endpoint metadata must declare its authoritative capability"
        );

        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        String contract = objectMapper.writerWithDefaultPrettyPrinter()
                .writeValueAsString(new EndpointInventory(2, endpoints.size(), endpoints)) + System.lineSeparator();

        Files.createDirectories(OUTPUT.getParent());
        Files.writeString(OUTPUT, contract, StandardCharsets.UTF_8);

        if (Boolean.getBoolean(UPDATE_PROPERTY)) {
            Files.createDirectories(BASELINE.getParent());
            Files.writeString(BASELINE, contract, StandardCharsets.UTF_8);
        }

        assertTrue(
                Files.isRegularFile(BASELINE),
                "Missing versioned endpoint contract baseline. Generate it intentionally with -D"
                        + UPDATE_PROPERTY + "=true"
        );

        String baselineContract = Files.readString(BASELINE, StandardCharsets.UTF_8);
        assertTrue(
                normalizeLineEndings(baselineContract).equals(normalizeLineEndings(contract)),
                "Runtime endpoint inventory differs from the reviewed baseline. "
                        + "Review target/production-readiness/endpoint-inventory.json, then regenerate "
                        + "intentionally with -D" + UPDATE_PROPERTY + "=true"
        );

    }

    private String normalizeLineEndings(String value) {
        return value.replace("\r\n", "\n");
    }

    private void assertUniqueRoutes(List<EndpointContract> endpoints) {
        Set<String> keys = new HashSet<>();
        List<String> duplicates = endpoints.stream()
                .map(endpoint -> endpoint.httpMethod() + " " + endpoint.path())
                .filter(key -> !keys.add(key))
                .distinct()
                .toList();
        assertTrue(duplicates.isEmpty(), "Duplicate runtime mappings found: " + duplicates);
    }

    private Ownership classify(String path, HandlerMethod handler) {
        EndpointOwnership explicit = handler.getMethodAnnotation(EndpointOwnership.class);
        if (explicit == null) {
            explicit = handler.getBeanType().getAnnotation(EndpointOwnership.class);
        }
        if (explicit != null) {
            return new Ownership(
                    explicit.consumer().name(),
                    explicit.owner(),
                    explicit.capability(),
                    explicit.dataScope().name(),
                    explicit.lifecycle().name(),
                    "EXPLICIT_CODE_METADATA",
                    explicit.reviewStatus()
            );
        }

        String className = handler.getBeanType().getSimpleName().toLowerCase(Locale.ROOT);
        String normalizedPath = path.toLowerCase(Locale.ROOT);

        if (normalizedPath.contains("webhook")
                || normalizedPath.equals("/appsubscription/res")
                || className.contains("webhook")) {
            return pendingOwnership("WEBHOOK", "external-payment-or-messaging-provider", "EXTERNAL_PROVIDER");
        }
        if (isPublic(path, className)) {
            return pendingOwnership("PUBLIC", "public-web-client", "PUBLIC");
        }
        if (normalizedPath.contains("/admin/")
                || normalizedPath.startsWith("/api/admin")
                || className.contains("admin")
                || className.contains("platform")) {
            return pendingOwnership("ADMIN_UI", "valueinsoft-web-admin", "PLATFORM");
        }
        return pendingOwnership("APPLICATION_UI", "valueinsoft-web-application", "REVIEW_REQUIRED");
    }

    private Ownership pendingOwnership(String consumerType, String ownerCandidate, String dataScope) {
        return new Ownership(
                consumerType,
                ownerCandidate,
                "",
                dataScope,
                "ACTIVE",
                "CONVENTION",
                "PENDING_MANUAL_REVIEW"
        );
    }

    private boolean isPublic(String path, String className) {
        String normalizedPath = path.toLowerCase(Locale.ROOT);
        return normalizedPath.equals("/authenticate")
                || normalizedPath.equals("/users/savenewuser")
                || normalizedPath.equals("/company/savecompany")
                || normalizedPath.equals("/company/getcompany")
                || normalizedPath.equals("/company/getcompanybyid")
                || normalizedPath.startsWith("/users/checkuseremail/")
                || normalizedPath.startsWith("/users/checkuserusername/")
                || normalizedPath.startsWith("/public/")
                || normalizedPath.startsWith("/api/public/")
                || className.contains("publiccatalog");
    }

    private String authorization(String path, HandlerMethod handler, Ownership ownership) {
        if (!ownership.capability().isBlank()) {
            return "CAPABILITY:" + ownership.capability();
        }
        if (isPublic(path, handler.getBeanType().getSimpleName().toLowerCase(Locale.ROOT))) {
            return "PUBLIC_ALLOWLIST_REVIEW_REQUIRED";
        }
        PreAuthorize methodAuthorization = handler.getMethodAnnotation(PreAuthorize.class);
        if (methodAuthorization != null) {
            return methodAuthorization.value();
        }
        PreAuthorize classAuthorization = handler.getBeanType().getAnnotation(PreAuthorize.class);
        if (classAuthorization != null) {
            return classAuthorization.value();
        }
        return "AUTHENTICATED_BASELINE_REVIEW_REQUIRED";
    }

    private String operationId(HandlerMethod handler, String method, String path) {
        String raw = handler.getBeanType().getSimpleName()
                + "_" + handler.getMethod().getName()
                + "_" + method
                + "_" + Integer.toUnsignedString(path.hashCode(), 36);
        return raw.replaceAll("[^A-Za-z0-9_]", "_");
    }

    private record Ownership(
            String consumerType,
            String ownerCandidate,
            String capability,
            String dataScope,
            String lifecycle,
            String ownershipBasis,
            String reviewStatus
    ) {
    }

    private record EndpointInventory(int schemaVersion, int endpointCount, List<EndpointContract> endpoints) {
    }

    private record EndpointContract(
            String operationId,
            String httpMethod,
            String path,
            String handlerClass,
            String handlerMethod,
            String consumerType,
            String ownerCandidate,
            String dataScope,
            String authorization,
            String ownershipBasis,
            String reviewStatus,
            String lifecycle
    ) {
    }
}
