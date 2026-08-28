package com.example.valueinsoftbackend.notification.stream;

import com.example.valueinsoftbackend.notification.config.NotificationProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SseConnectionRegistryTest {

    @Test
    void unregisterRemovesEmptySessionBucket() {
        NotificationProperties properties = new NotificationProperties();
        properties.getSse().setMaxConnectionsPerInstance(10);
        properties.getSse().setMaxConnectionsPerUser(2);
        SseConnectionRegistry registry =
                new SseConnectionRegistry(properties, new SimpleMeterRegistry());
        SseConnectionRegistry.Connection connection =
                new SseConnectionRegistry.Connection(new SseEmitter(), 42L, 7, "tab-1");

        assertTrue(registry.register(connection));
        assertEquals(1, registry.liveConnections());
        assertEquals(1, registry.trackedSessions());

        registry.unregister(connection);

        assertEquals(0, registry.liveConnections());
        assertEquals(0, registry.trackedSessions());
    }
}
