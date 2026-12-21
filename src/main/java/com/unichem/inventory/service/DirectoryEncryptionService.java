package com.unichem.inventory.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Reversible AES-GCM encryption for the directory bind password at rest.
 * Key from {@code app.directory.encryption-key} (base64 32-byte key or passphrase);
 * falls back to a SHA-256-derived key from the JWT secret for local/dev only.
 * Plaintext is never logged or returned by APIs.
 */
@Service
public class DirectoryEncryptionService {
    private static final Logger log = LoggerFactory.getLogger(DirectoryEncryptionService.class);
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public DirectoryEncryptionService(@Value("${app.directory.encryption-key:}") String configuredKey,
                                      @Value("${app.jwt.secret:}") String jwtSecret) {
        this.key = new SecretKeySpec(deriveKey(configuredKey, jwtSecret), "AES");
    }

    private byte[] deriveKey(String configuredKey, String jwtSecret) {
        try {
            if (configuredKey != null && !configuredKey.isBlank()) {
                byte[] decoded = null;
                try { decoded = Base64.getDecoder().decode(configuredKey.trim()); } catch (Exception ignored) { }
                if (decoded != null && decoded.length == 32) return decoded;
                return MessageDigest.getInstance("SHA-256").digest(configuredKey.trim().getBytes(StandardCharsets.UTF_8));
            }
            log.warn("Directory encryption key not configured (app.directory.encryption-key); deriving from JWT secret - set an explicit key in production");
            String material = jwtSecret != null && !jwtSecret.isBlank() ? jwtSecret : "unichem-inventory-directory-dev-key-change-me";
            return MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to initialize directory encryption");
        }
    }

    public String encrypt(String plain) {
        if (plain == null || plain.isBlank()) return null;
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to encrypt directory credential");
        }
    }

    public String decrypt(String encoded) {
        if (encoded == null || encoded.isBlank()) return "";
        try {
            byte[] all = Base64.getDecoder().decode(encoded.trim());
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(all, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(all, IV_LENGTH, all.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Stored directory credential cannot be decrypted");
        }
    }
}
