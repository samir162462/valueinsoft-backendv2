package com.example.valueinsoftbackend.ai;

import com.example.valueinsoftbackend.AbstractIntegrationTest;
import com.example.valueinsoftbackend.ai.controller.AiChatController;
import com.example.valueinsoftbackend.ai.provider.AiProvider;
import com.example.valueinsoftbackend.ai.service.AiModelClient;
import com.example.valueinsoftbackend.ai.service.AiRouterService;
import com.example.valueinsoftbackend.ai.service.FallbackAiModelClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** Guards the enabled side of the conditional AI component scan. */
@TestPropertySource(properties = {
        "vls.ai.enabled=true",
        "vls.ai.rag.enabled=false",
        "vls.ai.embedding.enabled=false"
})
class EnabledAiApplicationContextTest extends AbstractIntegrationTest {

    @Autowired ApplicationContext context;

    @Test
    void enabledContextLoadsProvidersRouterAndControllers() {
        assertThat(context.getBeansOfType(AiProvider.class)).hasSize(2);
        assertThat(context.getBeansOfType(AiRouterService.class)).hasSize(1);
        assertThat(context.getBeansOfType(AiChatController.class)).hasSize(1);
        assertThat(context.getBeansOfType(FallbackAiModelClient.class)).isEmpty();

        AiModelClient primaryClient = context.getBean(AiModelClient.class);
        assertThat(primaryClient).isInstanceOf(AiRouterService.class);
    }
}
