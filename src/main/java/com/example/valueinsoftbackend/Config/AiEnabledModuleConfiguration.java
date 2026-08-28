package com.example.valueinsoftbackend.Config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

/** Loads the complete AI graph only when the feature is enabled. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "vls.ai", name = "enabled", havingValue = "true", matchIfMissing = true)
@ComponentScan(basePackages = "com.example.valueinsoftbackend.ai")
public class AiEnabledModuleConfiguration {
}
