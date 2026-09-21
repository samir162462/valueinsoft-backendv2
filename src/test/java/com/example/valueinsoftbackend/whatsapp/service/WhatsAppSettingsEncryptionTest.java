package com.example.valueinsoftbackend.whatsapp.service;

import com.example.valueinsoftbackend.whatsapp.config.WhatsAppProperties;
import com.example.valueinsoftbackend.whatsapp.dto.WhatsAppSettingsRequest;
import com.example.valueinsoftbackend.whatsapp.exception.WhatsAppException;
import com.example.valueinsoftbackend.whatsapp.model.WhatsAppSettings;
import com.example.valueinsoftbackend.whatsapp.repository.WhatsAppSettingsRepository;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class WhatsAppSettingsEncryptionTest {
    @Test void disabledEncryptionBlocksNewTokensAndEnablementBeforeWritesButSettingsRemainReadable() {
        var encryption = new WhatsAppTokenEncryptionService(new WhatsAppProperties()); encryption.init();
        var repository = mock(WhatsAppSettingsRepository.class);
        when(repository.findByCompanyId(7)).thenReturn(WhatsAppSettings.builder().companyId(7).enabled(true).accessTokenEncrypted("old-ciphertext").build());
        var settings = new WhatsAppSettingsService(repository, encryption);
        var read = settings.getSettings(7);
        assertTrue(read.isHasToken()); assertFalse(read.isEnabled()); assertNull(read.getAccessTokenMasked());
        var request = new WhatsAppSettingsRequest(); request.setEnabled(true);
        assertThrows(WhatsAppException.class, () -> settings.saveSettings(7, request));
        request.setEnabled(false); request.setAccessToken("new-token");
        assertThrows(WhatsAppException.class, () -> settings.saveSettings(7, request));
        verify(repository, never()).upsert(any());
    }
    @Test void authorizedSaveMigratesHistoricalTokenAndRemainsReadableAfterLegacyKeyRetirement() throws Exception {
        String original = WhatsAppTokenEncryptionServiceTest.historical(WhatsAppTokenEncryptionServiceTest.KEY, "private-token");
        var encryption = new WhatsAppTokenEncryptionServiceTest().service(WhatsAppTokenEncryptionServiceTest.NEXT, WhatsAppTokenEncryptionServiceTest.KEY);
        var stored = new AtomicReference<>(WhatsAppSettings.builder().companyId(7).enabled(true).accessTokenEncrypted(original).build());
        var repository = mock(WhatsAppSettingsRepository.class);
        when(repository.findByCompanyId(7)).thenAnswer(i -> stored.get());
        when(repository.findByCompanyIdForUpdate(7)).thenAnswer(i -> stored.get());
        doAnswer(i -> { stored.set(i.getArgument(0)); return null; }).when(repository).upsert(any());
        var settings = new WhatsAppSettingsService(repository, encryption);
        var request = new WhatsAppSettingsRequest(); request.setEnabled(true);
        var response = settings.saveSettings(7, request);
        String migrated = stored.get().getAccessTokenEncrypted();
        assertNotEquals(original, migrated); assertTrue(migrated.startsWith("v1:"));
        assertEquals("private-token", new WhatsAppTokenEncryptionServiceTest().service(WhatsAppTokenEncryptionServiceTest.NEXT, null).decrypt(migrated));
        assertFalse(response.getAccessTokenMasked().contains("private-token"));
        verify(repository).upsert(any());
    }
    @Test void unreadableLegacyTokenDoesNotOverwriteStoredCredentials() {
        var encryption = new WhatsAppTokenEncryptionServiceTest().service(WhatsAppTokenEncryptionServiceTest.NEXT, null);
        var repository = mock(WhatsAppSettingsRepository.class);
        when(repository.findByCompanyIdForUpdate(7)).thenReturn(WhatsAppSettings.builder().companyId(7).accessTokenEncrypted("invalid-ciphertext").build());
        var settings = new WhatsAppSettingsService(repository, encryption);
        var request = new WhatsAppSettingsRequest(); request.setEnabled(true);
        assertThrows(WhatsAppException.class, () -> settings.saveSettings(7, request));
        verify(repository, never()).upsert(any());
    }
}
