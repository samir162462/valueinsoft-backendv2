package com.example.valueinsoftbackend.whatsapp.service;

import com.example.valueinsoftbackend.whatsapp.config.WhatsAppProperties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;

class WhatsAppEncryptionStartupTest {
    @ParameterizedTest @ValueSource(strings = {"prod", "dev"})
    void enabledMissingKeyFailsStartupInEveryProfile(String profile) {
        var properties = new WhatsAppProperties(); properties.setEncryptionEnabled(true);
        new ApplicationContextRunner().withPropertyValues("spring.profiles.active=" + profile)
                .withBean(WhatsAppProperties.class, () -> properties)
                .withBean(WhatsAppTokenEncryptionService.class)
                .run(context -> assertNotNull(context.getStartupFailure()));
    }
    @ParameterizedTest @ValueSource(strings = {"prod", "dev"})
    void disabledIntegrationStartsWithoutKeyInEveryProfile(String profile) {
        new ApplicationContextRunner().withPropertyValues("spring.profiles.active=" + profile)
                .withBean(WhatsAppProperties.class, WhatsAppProperties::new)
                .withBean(WhatsAppTokenEncryptionService.class)
                .run(context -> { assertNull(context.getStartupFailure()); assertFalse(context.getBean(WhatsAppTokenEncryptionService.class).isAvailable()); });
    }
}
