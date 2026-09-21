package com.example.valueinsoftbackend.ai.sql;

import com.example.valueinsoftbackend.ai.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AiSqlConfigurationTest {
    @Test void disabledByDefaultAndCanonicalNestedSwitchBinds() {
        assertFalse(new AiProperties().isSqlAgentEnabled());
        var properties = new Binder(new MapConfigurationPropertySource(
                Map.of("vls.ai.sql-agent.enabled", "true"))).bind("vls.ai", AiProperties.class).get();
        assertTrue(properties.isSqlAgentEnabled());
    }
}
