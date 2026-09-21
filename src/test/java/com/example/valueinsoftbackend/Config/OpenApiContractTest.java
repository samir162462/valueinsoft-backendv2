package com.example.valueinsoftbackend.Config;

import com.example.valueinsoftbackend.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Proves that springdoc describes every effective application mapping. The
 * endpoint snapshot detects surface changes; this detects documentation gaps
 * and duplicate or missing OpenAPI operation identifiers.
 */
@TestPropertySource(properties = {
        "vls.ai.enabled=true",
        "valueinsoft.notification.enabled=true",
        "valueinsoft.notification.control.module=false",
        "valueinsoft.notification.control.publish=false"
})
class OpenApiContractTest extends AbstractIntegrationTest {

    private static final Path OUTPUT = Path.of("target", "production-readiness", "openapi.json");
    private static final Set<String> HTTP_METHODS = Set.of(
            "get", "post", "put", "patch", "delete", "head", "options", "trace"
    );

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void publishedOpenApiCoversEveryRuntimeApplicationOperation() throws Exception {
        String response = mockMvc.perform(get("/v3/api-docs").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        JsonNode document = objectMapper.readTree(response);
        assertTrue(document.path("openapi").asText().startsWith("3."), "OpenAPI 3 document is required");
        assertFalse(document.path("info").path("version").asText().isBlank(), "API version is required");
        assertTrue(document.path("components").path("securitySchemes").has("bearerAuth"),
                "JWT bearer security scheme is required");

        Set<String> documentedOperations = documentedOperations(document);
        Set<String> runtimeOperations = runtimeOperations();
        Set<String> missing = new TreeSet<>(runtimeOperations);
        missing.removeAll(documentedOperations);
        assertTrue(missing.isEmpty(), "Runtime operations missing from OpenAPI: " + missing);

        Set<String> extra = new TreeSet<>(documentedOperations);
        extra.removeAll(runtimeOperations);
        assertTrue(extra.isEmpty(), "OpenAPI operations without a runtime mapping: " + extra);

        Files.createDirectories(OUTPUT.getParent());
        Files.writeString(
                OUTPUT,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(document) + System.lineSeparator(),
                StandardCharsets.UTF_8
        );
    }

    private Set<String> documentedOperations(JsonNode document) {
        Set<String> operations = new HashSet<>();
        Set<String> operationIds = new HashSet<>();
        document.path("paths").properties().forEach(pathEntry ->
                pathEntry.getValue().properties().forEach(methodEntry -> {
                    String method = methodEntry.getKey().toLowerCase(Locale.ROOT);
                    if (!HTTP_METHODS.contains(method)) {
                        return;
                    }
                    String operationId = methodEntry.getValue().path("operationId").asText();
                    assertFalse(operationId.isBlank(), method.toUpperCase(Locale.ROOT) + " "
                            + pathEntry.getKey() + " is missing operationId");
                    assertTrue(operationIds.add(operationId), "Duplicate OpenAPI operationId: " + operationId);
                    operations.add(method.toUpperCase(Locale.ROOT) + " " + normalizePath(pathEntry.getKey()));
                }));
        return operations;
    }

    private Set<String> runtimeOperations() {
        Set<String> operations = new HashSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            HandlerMethod handler = entry.getValue();
            if (!handler.getBeanType().getName().startsWith("com.example.valueinsoftbackend")) {
                continue;
            }
            Set<RequestMethod> methods = entry.getKey().getMethodsCondition().getMethods();
            assertFalse(methods.isEmpty(), "Every application mapping must declare an HTTP method: " + handler);
            for (String path : entry.getKey().getPatternValues()) {
                for (RequestMethod method : methods) {
                    operations.add(method.name() + " " + normalizePath(path));
                }
            }
        }
        return operations;
    }

    private String normalizePath(String path) {
        return path.replaceAll("\\{([^}:]+):[^}]+}", "{$1}");
    }
}
