package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

class DirectoryEventCryptoCoverageTest {
    private static final byte[] KEY = key();
    private static final String ENCODED_KEY =
            Base64.getEncoder().withoutPadding().encodeToString(KEY);

    private static byte[] key() {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (i + 1);
        return bytes;
    }

    @Test
    void timestampAcceptsSecondsAndMillisecondsButRejectsSkewAndGarbage() {
        long now = Instant.now().getEpochSecond();
        assertDoesNotThrow(() -> DirectoryEventCrypto.timestamp(Long.toString(now)));
        assertDoesNotThrow(() -> DirectoryEventCrypto.timestamp(Long.toString(now * 1000L)));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.timestamp(Long.toString(now - 1000)));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.timestamp(Long.toString(now + 1000)));
        assertThrows(RuntimeException.class, () -> DirectoryEventCrypto.timestamp("not-a-number"));
        assertThrows(RuntimeException.class, () -> DirectoryEventCrypto.timestamp(null));
    }

    @Test
    void signatureSortsPartsAndRejectsUnknownDigest() {
        String first = DirectoryEventCrypto.signature("SHA-256", "b", "a");
        String second = DirectoryEventCrypto.signature("SHA-256", "a", "b");
        assertEquals(first, second);
        assertEquals(64, first.length());
        assertEquals(32, DirectoryEventCrypto.signature("MD5", "a").length());
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.signature("NO-SUCH-ALGORITHM", "a"));
    }

    @Test
    void checkRejectsNullAndAcceptsCaseInsensitiveMatch() {
        assertDoesNotThrow(() -> DirectoryEventCrypto.check("abcd", "ABCD"));
        assertThrows(RuntimeException.class, () -> DirectoryEventCrypto.check("abcd", null));
        assertThrows(RuntimeException.class, () -> DirectoryEventCrypto.check("abcd", "abce"));
    }

    @Test
    void corporateEnvelopeRoundTripsAndRejectsMalformedKeysAndCiphertext() throws Exception {
        String valid = DirectoryEventCrypto.encryptCorporate("hello", ENCODED_KEY, "corp");
        assertEquals("hello", DirectoryEventCrypto.decryptCorporate(valid, ENCODED_KEY, "corp"));
        // Key material that is not valid Base64, too short, or null message.
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.encryptCorporate("hello", "%%%", "corp"));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.encryptCorporate(
                                "hello",
                                Base64.getEncoder()
                                        .withoutPadding()
                                        .encodeToString(new byte[16]),
                                "corp"));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.encryptCorporate(null, ENCODED_KEY, "corp"));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.decryptCorporate("!!!", ENCODED_KEY, "corp"));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                Base64.getEncoder().encodeToString(new byte[10]),
                                ENCODED_KEY,
                                "corp"));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                valid,
                                Base64.getEncoder()
                                        .withoutPadding()
                                        .encodeToString(new byte[16]),
                                "corp"));
    }

    @Test
    void corporateDecryptRejectsShortPaddingMismatchAndLengthOverflow() throws Exception {
        byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] scope = "corp".getBytes(StandardCharsets.UTF_8);

        // valid envelope proves the helper format matches the production parser
        assertEquals(
                "hello",
                DirectoryEventCrypto.decryptCorporate(
                        ciphertext(envelope(16, body.length, body, scope, 3)),
                        ENCODED_KEY,
                        "corp"));

        // padding byte is zero
        byte[] zeroPadding = new byte[32];
        ByteBuffer.wrap(zeroPadding, 16, 4).putInt(0);
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                ciphertext(zeroPadding), ENCODED_KEY, "corp"));

        // padding byte greater than 32
        byte[] hugePadding = new byte[32];
        hugePadding[31] = 33;
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                ciphertext(hugePadding), ENCODED_KEY, "corp"));

        // padding bytes are inconsistent
        byte[] inconsistent = new byte[32];
        inconsistent[30] = 1;
        inconsistent[31] = 2;
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                ciphertext(inconsistent), ENCODED_KEY, "corp"));

        // declared body length is negative
        byte[] negativeLength = new byte[32];
        negativeLength[31] = 1;
        ByteBuffer.wrap(negativeLength, 16, 4).putInt(-1);
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                ciphertext(negativeLength), ENCODED_KEY, "corp"));

        // declared body length overflows the unpadded block
        byte[] tooLong = new byte[32];
        tooLong[31] = 1;
        ByteBuffer.wrap(tooLong, 16, 4).putInt(100);
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                ciphertext(tooLong), ENCODED_KEY, "corp"));

        // decrypted block is shorter than the 20 byte envelope plus padding
        byte[] shortBlock = new byte[16];
        shortBlock[15] = 1;
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                ciphertext(shortBlock), ENCODED_KEY, "corp"));

        // receiver scope mismatch
        byte[] otherScope =
                envelope(16, body.length, body, "other".getBytes(StandardCharsets.UTF_8), 2);
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptCorporate(
                                ciphertext(otherScope), ENCODED_KEY, "corp"));
    }

    @Test
    void feishuSignatureCoversTimestampAndRejectsStaleOrMissingSignature() throws Exception {
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String nonce = "nonce";
        String key = "encrypt-key";
        String body = "{\"encrypt\":\"x\"}";
        String signature =
                hex(
                        MessageDigest.getInstance("SHA-256")
                                .digest(
                                        (timestamp + nonce + key + body)
                                                .getBytes(StandardCharsets.UTF_8)));
        assertDoesNotThrow(
                () -> DirectoryEventCrypto.feishuSignature(timestamp, nonce, key, body, signature));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.feishuSignature(
                                timestamp, nonce, key, body, null));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.feishuSignature(
                                "0", nonce, key, body, signature));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.feishuSignature(
                                "bad", nonce, key, body, signature));
    }

    @Test
    void feishuDecryptRoundTripsAndRejectsShortCorruptOrInvalidInput() throws Exception {
        String encrypted = feishuEncrypted("{\"EventType\":\"contact\"}", "encrypt-key");
        assertEquals(
                "{\"EventType\":\"contact\"}",
                DirectoryEventCrypto.decryptFeishu(encrypted, "encrypt-key"));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptFeishu(
                                Base64.getEncoder().encodeToString(new byte[20]), "encrypt-key"));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryEventCrypto.decryptFeishu(
                                Base64.getEncoder().encodeToString(new byte[40]), "encrypt-key"));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryEventCrypto.decryptFeishu("%%%", "encrypt-key"));
    }

    private static String ciphertext(byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(KEY, "AES"),
                new IvParameterSpec(Arrays.copyOf(KEY, 16)));
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain));
    }

    private static byte[] envelope(
            int randomLength, int length, byte[] body, byte[] scope, int padding) {
        int total = 20 + body.length + scope.length + padding;
        byte[] plain = new byte[total];
        ByteBuffer.wrap(plain, 16, 4).putInt(length);
        System.arraycopy(body, 0, plain, 20, body.length);
        System.arraycopy(scope, 0, plain, 20 + body.length, scope.length);
        for (int i = total - padding; i < total; i++) plain[i] = (byte) padding;
        return plain;
    }

    private static String feishuEncrypted(String message, String encryptKey) throws Exception {
        byte[] key =
                MessageDigest.getInstance("SHA-256")
                        .digest(encryptKey.getBytes(StandardCharsets.UTF_8));
        byte[] iv = new byte[16];
        for (int i = 0; i < iv.length; i++) iv[i] = (byte) (i + 1);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] encrypted = cipher.doFinal(message.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(encrypted, 0, out, iv.length, encrypted.length);
        return Base64.getEncoder().encodeToString(out);
    }

    private static String hex(byte[] bytes) {
        return java.util.HexFormat.of().formatHex(bytes);
    }
}
