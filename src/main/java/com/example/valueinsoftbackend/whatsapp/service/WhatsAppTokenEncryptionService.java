package com.example.valueinsoftbackend.whatsapp.service;

import com.example.valueinsoftbackend.whatsapp.config.WhatsAppProperties;
import com.example.valueinsoftbackend.whatsapp.exception.WhatsAppException;
import jakarta.annotation.PostConstruct;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

@Service
public class WhatsAppTokenEncryptionService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final WhatsAppProperties properties;
    private SecretKeySpec currentKey;
    private SecretKeySpec legacyKey;
    private String currentId;
    private String legacyId;

    public WhatsAppTokenEncryptionService(WhatsAppProperties properties) { this.properties = properties; }

    @PostConstruct
    public void init() {
        currentKey = null;
        legacyKey = null;
        if (!properties.isEncryptionEnabled()) return;
        currentKey = key(properties.getEncryptionKey(), false);
        currentId = keyId(currentKey);
        if (properties.getLegacyEncryptionKey() != null && !properties.getLegacyEncryptionKey().isBlank()) {
            legacyKey = key(properties.getLegacyEncryptionKey(), true);
            legacyId = keyId(legacyKey);
        }
    }

    private static SecretKeySpec key(String value, boolean legacy) {
        try {
            if (value == null || value.isBlank()) throw new IllegalArgumentException();
            byte[] bytes;
            if (value.startsWith("base64:")) {
                bytes = Base64.getDecoder().decode(value.substring(7));
            } else {
                bytes = value.getBytes(StandardCharsets.UTF_8);
                // Explicit compatibility with the previous configured-key byte truncation.
                if (legacy && bytes.length >= 32) bytes = Arrays.copyOf(bytes, 32);
            }
            if (bytes.length != 32) throw new IllegalArgumentException();
            for (String known : new String[]{"fallback_dev_key_32_bytes_length", "fallback_dev_key_32_bytes_length!"}) {
                if (Arrays.equals(bytes, Arrays.copyOf(known.getBytes(StandardCharsets.UTF_8), 32))) {
                    throw new IllegalArgumentException();
                }
            }
            return new SecretKeySpec(bytes, "AES");
        } catch (RuntimeException exception) {
            throw new IllegalStateException("WhatsApp encryption requires a private 32-byte key (UTF-8 or base64: encoding); built-in keys are forbidden.");
        }
    }

    private static String keyId(SecretKeySpec key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()), 0, 8);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Encryption initialization failed");
        }
    }

    public boolean isAvailable() { return currentKey != null; }

    public void requireAvailable() {
        if (!isAvailable()) throw new WhatsAppException(HttpStatus.SERVICE_UNAVAILABLE,
                "WHATSAPP_ENCRYPTION_DISABLED", "CONFIGURATION", "WhatsApp token encryption is disabled");
    }

    public String encrypt(String plaintext) {
        if (plaintext == null) return null;
        requireAvailable();
        try {
            String header = "v1:" + currentId + ":";
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, currentKey, new GCMParameterSpec(128, iv));
            cipher.updateAAD(header.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = Arrays.copyOf(iv, iv.length + ciphertext.length);
            System.arraycopy(ciphertext, 0, payload, iv.length, ciphertext.length);
            return header + Base64.getEncoder().encodeToString(payload);
        } catch (Exception exception) {
            throw new WhatsAppException(HttpStatus.INTERNAL_SERVER_ERROR, "ENCRYPTION_ERROR", "INTERNAL", "Failed to encrypt access token");
        }
    }

    public String decrypt(String encryptedText) {
        if (encryptedText == null) return null;
        requireAvailable();
        try {
            if (encryptedText.contains(":")) {
                String[] parts = encryptedText.split(":", -1);
                if (parts.length != 3 || !"v1".equals(parts[0])) throw new IllegalArgumentException();
                SecretKeySpec selected = parts[1].equals(currentId) ? currentKey
                        : legacyKey != null && parts[1].equals(legacyId) ? legacyKey : null;
                if (selected == null) throw new IllegalArgumentException();
                return decryptPayload(parts[2], selected, parts[0] + ":" + parts[1] + ":");
            }
            // Unversioned historical ciphertext used IV || GCM ciphertext with no AAD.
            try { return decryptPayload(encryptedText, currentKey, null); }
            catch (Exception exception) {
                if (legacyKey == null) throw exception;
                return decryptPayload(encryptedText, legacyKey, null);
            }
        } catch (Exception exception) {
            // Do not log key material, ciphertext, plaintext, or crypto exception causes.
            throw new WhatsAppException(HttpStatus.INTERNAL_SERVER_ERROR, "DECRYPTION_ERROR", "INTERNAL", "Failed to decrypt access token");
        }
    }

    private String decryptPayload(String payload, SecretKeySpec key, String header) throws Exception {
        byte[] bytes = Base64.getDecoder().decode(payload);
        if (bytes.length < 28) throw new IllegalArgumentException();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, bytes, 0, 12));
        if (header != null) cipher.updateAAD(header.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(bytes, 12, bytes.length - 12), StandardCharsets.UTF_8);
    }

    public boolean needsReencryption(String ciphertext) {
        requireAvailable();
        return ciphertext != null && !ciphertext.startsWith("v1:" + currentId + ":");
    }

    /** Explicitly migrates one token; callers must persist it within their authorized save. */
    public String reencrypt(String ciphertext) { return encrypt(decrypt(ciphertext)); }
}
