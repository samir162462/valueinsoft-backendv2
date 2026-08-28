package com.example.valueinsoftbackend.ai;

import com.example.valueinsoftbackend.AbstractIntegrationTest;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.ai.audit.AiUsageLogService;
import com.example.valueinsoftbackend.ai.cache.AiInsightCacheService;
import com.example.valueinsoftbackend.ai.config.AiProperties;
import com.example.valueinsoftbackend.ai.controller.DisabledAiController;
import com.example.valueinsoftbackend.ai.provider.AiProvider;
import com.example.valueinsoftbackend.ai.service.AiChatService;
import com.example.valueinsoftbackend.ai.service.AiCostTrackingService;
import com.example.valueinsoftbackend.ai.service.AiModelClient;
import com.example.valueinsoftbackend.ai.service.AiPermissionService;
import com.example.valueinsoftbackend.ai.service.AiRateLimitService;
import com.example.valueinsoftbackend.ai.service.AiRouterService;
import com.example.valueinsoftbackend.ai.service.AiSecurityContextResolver;
import com.example.valueinsoftbackend.ai.service.FallbackAiModelClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Proves the AI-off production context retains contracts without the heavy AI graph. */
@TestPropertySource(properties = {"vls.ai.enabled=false", "vls.ai.rag.enabled=false"})
class DisabledAiApplicationContextTest extends AbstractIntegrationTest {

    private static final Path EVIDENCE_FILE = Path.of(
            "target", "production-readiness", "disabled-ai-context.json");

    @Autowired ApplicationContext context;
    @Autowired AiProperties properties;
    @Autowired AiPermissionService permissions;
    @Autowired ObjectMapper objectMapper;

    @Test
    void disabledContextStartsAndRecordsBeanBaseline() throws IOException {
        assertThat(properties.isEnabled()).isFalse();
        require(AiProperties.class);
        require(AiSecurityContextResolver.class);
        require(AiPermissionService.class);
        require(AiRateLimitService.class);
        require(AiCostTrackingService.class);
        require(AiInsightCacheService.class);
        require(AiUsageLogService.class);
        require(AiModelClient.class);
        require(DisabledAiController.class);

        Map<String, String> aiBeans = findAiBeans();
        Map<String, AiProvider> providers = context.getBeansOfType(AiProvider.class);
        Map<String, AiModelClient> clients = context.getBeansOfType(AiModelClient.class);
        assertThat(aiBeans).hasSizeGreaterThanOrEqualTo(10).hasSizeLessThanOrEqualTo(14);
        assertThat(providers).isEmpty();
        assertThat(clients).hasSize(1);
        assertThat(clients.values().iterator().next()).isInstanceOf(FallbackAiModelClient.class);
        assertThat(context.getBeansOfType(AiRouterService.class)).isEmpty();
        assertThat(context.getBeansOfType(AiChatService.class)).isEmpty();
        writeEvidence(aiBeans, providers.keySet(), clients.keySet());
    }

    private <T> void require(Class<T> type) {
        assertThat(context.getBeansOfType(type)).as(type.getSimpleName()).isNotEmpty();
    }

    private Map<String, String> findAiBeans() {
        Map<String, String> result = new TreeMap<>();
        for (String name : context.getBeanDefinitionNames()) {
            Class<?> type = context.getType(name);
            if (type != null && type.getPackageName().startsWith("com.example.valueinsoftbackend.ai")) {
                result.put(name, type.getName());
            }
        }
        return result;
    }

    private void writeEvidence(Map<String, String> beans,
                               Set<String> providerNames,
                               Set<String> clientNames) throws IOException {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("aiEnabled", false);
        evidence.put("applicationStarted", true);
        evidence.put("preCutoverAiBeanCount", 76);
        String disabledMessage = String.join(Character.toString(32), "AI", "assistant", "is", "disabled");
        evidence.put("aiDisabledContract", Map.of(
                "httpStatus", 503, "code", "AI_DISABLED", "message", disabledMessage));
        evidence.put("aiBeanCount", beans.size());
        evidence.put("avoidedAiBeanCount", 76 - beans.size());
        evidence.put("aiProviderBeanNames", providerNames.stream().sorted().toList());
        evidence.put("aiModelClientBeanNames", clientNames.stream().sorted().toList());
        evidence.put("aiBeans", beans);
        Files.createDirectories(EVIDENCE_FILE.getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(EVIDENCE_FILE.toFile(), evidence);
    }

    @Test
    void disabledContextPreservesErrorContract() {
        ApiException error;
        try {
            permissions.validateAiEnabled();
            throw new AssertionError();
        } catch (ApiException caught) {
            error = caught;
        }
        assertThat(error.getStatus().value()).isEqualTo(503);
        assertThat(error.getCode()).isEqualTo("AI_DISABLED");
        String expected = String.join(Character.toString(32), "AI", "assistant", "is", "disabled");
        assertThat(error.getMessage()).isEqualTo(expected);
    }

    @Test
    @WithMockUser(username = "disabled-ai-test", roles = "USER")
    void disabledHttpFacadePreservesErrorContract() throws Exception {
        mockMvc.perform(get("/api/ai/conversations"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_DISABLED"))
                .andExpect(jsonPath("$.message").value("AI assistant is disabled"));
    }
}
