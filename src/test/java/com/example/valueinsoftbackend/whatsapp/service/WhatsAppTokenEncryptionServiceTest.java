package com.example.valueinsoftbackend.whatsapp.service;

import com.example.valueinsoftbackend.whatsapp.config.WhatsAppProperties;
import com.example.valueinsoftbackend.whatsapp.exception.WhatsAppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class WhatsAppTokenEncryptionServiceTest {
    static final String KEY = "0123456789abcdef0123456789abcdef";
    static final String NEXT = "abcdef0123456789abcdef0123456789";
    WhatsAppTokenEncryptionService service(String key, String legacy) {
        var properties = new WhatsAppProperties();
        properties.setEncryptionEnabled(true);
        properties.setEncryptionKey(key);
        properties.setLegacyEncryptionKey(legacy);
        var service = new WhatsAppTokenEncryptionService(properties);
        service.init();
        return service;
    }
    @ParameterizedTest @ValueSource(strings = {"", "EAAG-test-token", "رمز-الوصول-٩٨٧"})
    void roundTripUsesFreshIvAndVersionedEnvelope(String token) {
        var service = service(KEY, null);
        String a = service.encrypt(token), b = service.encrypt(token);
        assertTrue(a.startsWith("v1:"));
        assertNotEquals(a, b);
        assertEquals(token, service.decrypt(a));
        assertEquals(token, service.decrypt(b));
        assertFalse(service.needsReencryption(a));
    }
    @ParameterizedTest @NullAndEmptySource
    @ValueSource(strings = {"short", "0123456789abcdef0123456789abcdef-extra", "base64:invalid", "fallback_dev_key_32_bytes_length!"})
    void invalidEnabledKeysFailInitializationWithoutEchoingSecrets(String key) {
        var failure = assertThrows(IllegalStateException.class, () -> service(key, null));
        assertNull(failure.getCause());
        if (key != null && !key.isEmpty()) assertFalse(failure.getMessage().contains(key));
    }
    @Test void rejectsMultibyteOversizedKeyRatherThanTruncatingIt() {
        assertThrows(IllegalStateException.class, () -> service("م".repeat(32), null));
        var exact = service("م".repeat(16), null);
        assertEquals("test", exact.decrypt(exact.encrypt("test")));
    }
    @Test void base64DecodesToExactly32BytesAndDoesNotBypassKnownKeyRejection() {
        String encoded = "base64:" + Base64.getEncoder().encodeToString(KEY.getBytes(StandardCharsets.UTF_8));
        assertEquals("test", service(encoded, null).decrypt(service(KEY, null).encrypt("test")));
        assertThrows(IllegalStateException.class, () -> service("base64:" + Base64.getEncoder().encodeToString(new byte[31]), null));
        String known = "base64:" + Base64.getEncoder().encodeToString(Arrays.copyOf("fallback_dev_key_32_bytes_length".getBytes(StandardCharsets.UTF_8), 32));
        assertThrows(IllegalStateException.class, () -> service(known, null));
        assertThrows(IllegalStateException.class, () -> service(KEY, known));
    }
    @Test void disabledIntegrationStartsWithoutKeysButCannotEncryptOrDecrypt() {
        var service = new WhatsAppTokenEncryptionService(new WhatsAppProperties());
        service.init();
        assertFalse(service.isAvailable());
        assertNull(service.encrypt(null));
        assertNull(service.decrypt(null));
        assertEquals("WHATSAPP_ENCRYPTION_DISABLED", assertThrows(WhatsAppException.class, () -> service.encrypt("token")).getCode());
        assertThrows(WhatsAppException.class, () -> service.decrypt("ciphertext"));
    }
    @Test void wrongKeysTamperingAndHeaderDowngradesFailWithoutSensitiveCauses() {
        var service = service(KEY, null);
        String encrypted = service.encrypt("PRIVATE_TOKEN");
        assertThrows(WhatsAppException.class, () -> service(NEXT, null).decrypt(encrypted));
        String[] parts = encrypted.split(":");
        byte[] bytes = Base64.getDecoder().decode(parts[2]);
        for (int position : new int[]{0, bytes.length - 1}) {
            byte[] tampered = bytes.clone(); tampered[position] ^= 1;
            var error = assertThrows(WhatsAppException.class, () -> service.decrypt(parts[0] + ":" + parts[1] + ":" + Base64.getEncoder().encodeToString(tampered)));
            assertEquals("DECRYPTION_ERROR", error.getCode());
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("PRIVATE_TOKEN"));
        }
        assertThrows(WhatsAppException.class, () -> service.decrypt(parts[2]));
        assertThrows(WhatsAppException.class, () -> service.decrypt(encrypted.replace("v1:", "v2:")));
        assertThrows(WhatsAppException.class, () -> service.decrypt("v1:unknown:" + parts[2]));
    }
    @ParameterizedTest @ValueSource(strings = {"not-base64!", "", "AQID", "v1:bad", "v1:bad:bad:bad"})
    void malformedCiphertextsFailSafely(String ciphertext) {
        assertThrows(WhatsAppException.class, () -> service(KEY, null).decrypt(ciphertext));
    }
    @Test void explicitLegacyKeyReadsOldEnvelopeAndRotationAllowsKeyRetirement() {
        String old = service(KEY, null).encrypt("token");
        var rotating = service(NEXT, KEY);
        assertEquals("token", rotating.decrypt(old));
        assertTrue(rotating.needsReencryption(old));
        String migrated = rotating.reencrypt(old);
        assertEquals("token", service(NEXT, null).decrypt(migrated));
        assertThrows(WhatsAppException.class, () -> service(NEXT, null).decrypt(old));
        assertThrows(WhatsAppException.class, () -> service(KEY, null).decrypt(migrated));
    }
    @Test void readsHistoricalUnversionedCiphertextWithConfiguredKey() throws Exception {
        String old = historical(KEY, "old-token");
        var current = service(KEY, null);
        assertEquals("old-token", current.decrypt(old));
        assertTrue(current.needsReencryption(old));
        assertEquals("old-token", current.decrypt(current.reencrypt(old)));
    }
    @Test void explicitLegacySettingReproducesOldByteTruncationOnlyForReading() throws Exception {
        for (String previous : new String[]{KEY + "old-tail", "م".repeat(32)}) {
            String old = historical(previous, "old-token");
            var rotating = service(NEXT, previous);
            assertEquals("old-token", rotating.decrypt(old));
            assertEquals("old-token", service(NEXT, null).decrypt(rotating.reencrypt(old)));
        }
    }
    @Test void propertiesToStringNeverIncludesKeyValues() {
        var properties = new WhatsAppProperties();
        properties.setEncryptionKey(KEY); properties.setLegacyEncryptionKey(NEXT);
        assertFalse(properties.toString().contains(KEY));
        assertFalse(properties.toString().contains(NEXT));
    }
    static String historical(String key, String token) throws Exception {
        byte[] iv = new byte[12]; Arrays.fill(iv, (byte) 7);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Arrays.copyOf(key.getBytes(StandardCharsets.UTF_8), 32), "AES"), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        byte[] payload = Arrays.copyOf(iv, iv.length + encrypted.length);
        System.arraycopy(encrypted, 0, payload, iv.length, encrypted.length);
        return Base64.getEncoder().encodeToString(payload);
    }
}
