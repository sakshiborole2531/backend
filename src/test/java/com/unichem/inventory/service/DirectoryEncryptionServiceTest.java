package com.unichem.inventory.service;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DirectoryEncryptionServiceTest {

    private final String keyB64 = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void encryptDecryptRoundTripAndCiphertextDiffersFromPlaintext() {
        DirectoryEncryptionService service = new DirectoryEncryptionService(keyB64, "");
        String encrypted = service.encrypt("bind-secret-123");
        assertThat(encrypted).isNotBlank().doesNotContain("bind-secret-123");
        assertThat(service.decrypt(encrypted)).isEqualTo("bind-secret-123");
        // Random IV: same plaintext encrypts differently each time.
        assertThat(service.encrypt("bind-secret-123")).isNotEqualTo(encrypted);
    }

    @Test
    void decryptWithWrongKeyFails() {
        DirectoryEncryptionService service = new DirectoryEncryptionService(keyB64, "");
        byte[] otherKey = new byte[32];
        java.util.Arrays.fill(otherKey, (byte) 7);
        DirectoryEncryptionService other = new DirectoryEncryptionService(
                Base64.getEncoder().encodeToString(otherKey), "");
        String encrypted = service.encrypt("bind-secret-123");
        assertThatThrownBy(() -> other.decrypt(encrypted)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void blankValuesAreHandled() {
        DirectoryEncryptionService service = new DirectoryEncryptionService(keyB64, "");
        assertThat(service.encrypt(null)).isNull();
        assertThat(service.encrypt("")).isNull();
        assertThat(service.decrypt(null)).isEmpty();
        assertThat(service.decrypt("")).isEmpty();
    }
}
