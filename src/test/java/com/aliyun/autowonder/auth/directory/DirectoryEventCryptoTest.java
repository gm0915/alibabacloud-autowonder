package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

class DirectoryEventCryptoTest {
    private static final String AES =
            Base64.getEncoder().withoutPadding().encodeToString(new byte[32]);

    @Test
    void corporateEnvelopeIsTenantBoundAndRejectsTampering() {
        String encrypted =
                DirectoryEventCrypto.encryptCorporate(
                        "{\"EventType\":\"check_url\"}", AES, "corp-a");
        assertEquals(
                "{\"EventType\":\"check_url\"}",
                DirectoryEventCrypto.decryptCorporate(encrypted, AES, "corp-a"));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.decryptCorporate(encrypted, AES, "corp-b"));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.decryptCorporate(encrypted.substring(1), AES, "corp-a"));
    }

    @Test
    void rejectsStaleTimestampAndIncorrectSignature() {
        String now = Long.toString(Instant.now().getEpochSecond());
        assertDoesNotThrow(() -> DirectoryEventCrypto.timestamp(now));
        assertThrows(RuntimeException.class, () -> DirectoryEventCrypto.timestamp("0"));
        assertThrows(RuntimeException.class, () -> DirectoryEventCrypto.check("abcd", "abce"));
        assertDoesNotThrow(() -> DirectoryEventCrypto.check("abcd", "ABCD"));
    }

    @Test
    void feishuSignatureCoversOriginalBody() {
        String timestamp = Long.toString(Instant.now().getEpochSecond()),
                nonce = "nonce",
                key = "encryption-key",
                body = "{\"encrypt\":\"payload\"}";
        String signature;
        try {
            signature =
                    HexFormat.of()
                            .formatHex(
                                    java.security.MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    (timestamp + nonce + key + body)
                                                            .getBytes(
                                                                    java.nio.charset
                                                                            .StandardCharsets
                                                                            .UTF_8)));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        String signed = signature;
        assertDoesNotThrow(
                () -> DirectoryEventCrypto.feishuSignature(timestamp, nonce, key, body, signed));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.feishuSignature(
                                timestamp, nonce, key, body + " ", signed));
    }
}
