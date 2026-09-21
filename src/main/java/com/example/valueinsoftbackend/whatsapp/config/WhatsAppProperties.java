package com.example.valueinsoftbackend.whatsapp.config;

import lombok.Data;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;



@Component
@ConfigurationProperties(prefix = "vls.whatsapp")
@Data

public class WhatsAppProperties {

    private boolean encryptionEnabled = false;
    @lombok.ToString.Exclude
    private String encryptionKey;
    @lombok.ToString.Exclude
    private String legacyEncryptionKey;
    private String defaultGraphApiVersion = "v21.0";
    private int requestTimeoutMs = 30000;
    private int maxMessageBodyLength = 4096;
    private int maxRetryAttempts = 3;
    private long retryInitialDelayMs = 1000;


}
