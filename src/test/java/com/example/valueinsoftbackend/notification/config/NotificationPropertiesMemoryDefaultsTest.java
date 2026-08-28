package com.example.valueinsoftbackend.notification.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NotificationPropertiesMemoryDefaultsTest {

    @Test
    void fiveShopSseDefaultsAreBounded() {
        NotificationProperties properties = new NotificationProperties();

        assertEquals(2, properties.getSse().getMaxConnectionsPerUser());
        assertEquals(200, properties.getSse().getMaxConnectionsPerInstance());
    }
}
