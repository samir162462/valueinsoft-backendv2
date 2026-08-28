package com.example.valueinsoftbackend.Config;

import com.example.valueinsoftbackend.ai.audit.AiRateLimitRepository;
import com.example.valueinsoftbackend.ai.audit.AiUsageLogRepository;
import com.example.valueinsoftbackend.ai.audit.AiUsageLogService;
import com.example.valueinsoftbackend.ai.audit.AiUsageMeteringContext;
import com.example.valueinsoftbackend.ai.cache.AiInsightCacheService;
import com.example.valueinsoftbackend.ai.config.AiProperties;
import com.example.valueinsoftbackend.ai.controller.DisabledAiController;
import com.example.valueinsoftbackend.ai.memory.AiConversationRepository;
import com.example.valueinsoftbackend.ai.service.AiCostTrackingService;
import com.example.valueinsoftbackend.ai.service.AiPermissionService;
import com.example.valueinsoftbackend.ai.service.AiRateLimitService;
import com.example.valueinsoftbackend.ai.service.AiSecurityContextResolver;
import com.example.valueinsoftbackend.ai.service.FallbackAiModelClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Minimal compatibility surface retained when AI is disabled.
 *
 * <p>Non-AI modules share tenant/security, billing and audit types from the AI
 * package. Importing those exact classes keeps their contracts available
 * without scanning providers, tools, RAG, chat memory or SQL-agent beans.</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "vls.ai", name = "enabled", havingValue = "false")
@EnableConfigurationProperties(AiProperties.class)
@Import({
        AiSecurityContextResolver.class,
        AiPermissionService.class,
        AiRateLimitService.class,
        AiRateLimitRepository.class,
        AiCostTrackingService.class,
        AiInsightCacheService.class,
        AiUsageLogService.class,
        AiUsageLogRepository.class,
        AiUsageMeteringContext.class,
        AiConversationRepository.class,
        FallbackAiModelClient.class,
        DisabledAiController.class
})
public class AiDisabledFacadeConfiguration {
}
