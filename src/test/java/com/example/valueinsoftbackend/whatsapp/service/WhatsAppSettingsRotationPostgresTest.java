package com.example.valueinsoftbackend.whatsapp.service;

import com.example.valueinsoftbackend.AbstractPostgresIntegrationTest;
import com.example.valueinsoftbackend.whatsapp.dto.WhatsAppSettingsRequest;
import com.example.valueinsoftbackend.whatsapp.model.WhatsAppSettings;
import com.example.valueinsoftbackend.whatsapp.repository.WhatsAppSettingsRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

class WhatsAppSettingsRotationPostgresTest extends AbstractPostgresIntegrationTest {
    @Autowired WhatsAppSettingsRepository repository;
    @Autowired PlatformTransactionManager transactions;

    @Test void existingTextColumnPersistsVersionedRotationAndRollbackPreservesOldToken() throws Exception {
        long company = 980001;
        var tx = new TransactionTemplate(transactions);
        var fixture = new WhatsAppTokenEncryptionServiceTest();
        String old = WhatsAppTokenEncryptionServiceTest.historical(WhatsAppTokenEncryptionServiceTest.KEY, "legacy-token");
        tx.executeWithoutResult(status -> repository.upsert(WhatsAppSettings.builder().companyId(company).enabled(true)
                .accessTokenEncrypted(old).graphApiVersion("v21.0").build()));
        var service = new WhatsAppSettingsService(repository,
                fixture.service(WhatsAppTokenEncryptionServiceTest.NEXT, WhatsAppTokenEncryptionServiceTest.KEY));
        var request = new WhatsAppSettingsRequest(); request.setEnabled(true);
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            service.saveSettings(company, request);
            throw new IllegalStateException("force rollback");
        }));
        assertEquals(old, repository.findByCompanyId(company).getAccessTokenEncrypted());
        tx.executeWithoutResult(status -> service.saveSettings(company, request));
        String migrated = repository.findByCompanyId(company).getAccessTokenEncrypted();
        assertTrue(migrated.startsWith("v1:")); assertNotEquals(old, migrated);
        assertEquals("legacy-token", fixture.service(WhatsAppTokenEncryptionServiceTest.NEXT, null).decrypt(migrated));
    }
}
