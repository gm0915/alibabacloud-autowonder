package com.aliyun.autowonder.auth.directory;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** 厂商回调密码学边界；调用者只使用验证后的明文，错误不携带密文/密钥。 */
final class DirectoryEventCrypto {
    private DirectoryEventCrypto() {}

    static void timestamp(String timestamp) {
        try {
            long value = Long.parseLong(timestamp);
            if (value > 100000000000L) value /= 1000;
            long now = Instant.now().getEpochSecond();
            if (value < now - 300 || value > now + 60) throw DirectoryMappingService.invalid();
        } catch (NumberFormatException exception) {
            throw DirectoryMappingService.invalid();
        }
    }

    static String signature(String algorithm, String... parts) {
        try {
            String[] sorted = parts.clone();
            Arrays.sort(sorted);
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance(algorithm)
                                    .digest(
                                            String.join("", sorted)
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw DirectoryMappingService.invalid();
        }
    }

    static void check(String expected, String actual) {
        if (actual == null
                || !MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.US_ASCII),
                        actual.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII)))
            throw DirectoryMappingService.invalid();
    }

    static String decryptCorporate(String encrypted, String encodedKey, String receiver) {
        try {
            byte[] key = Base64.getDecoder().decode(encodedKey + "=");
            if (key.length != 32) throw DirectoryMappingService.invalid();
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOf(key, 16)));
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(encrypted));
            int padding = plain[plain.length - 1] & 255;
            if (padding < 1 || padding > 32 || plain.length < 20 + padding)
                throw DirectoryMappingService.invalid();
            for (int i = plain.length - padding; i < plain.length; i++)
                if ((plain[i] & 255) != padding) throw DirectoryMappingService.invalid();
            int length = ByteBuffer.wrap(plain, 16, 4).getInt();
            if (length < 0 || 20 + length > plain.length - padding)
                throw DirectoryMappingService.invalid();
            String scope =
                    new String(
                            plain,
                            20 + length,
                            plain.length - padding - 20 - length,
                            StandardCharsets.UTF_8);
            if (!Objects.equals(receiver, scope)) throw DirectoryMappingService.invalid();
            return new String(plain, 20, length, StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw DirectoryMappingService.invalid();
        }
    }

    static String encryptCorporate(String message, String encodedKey, String receiver) {
        try {
            byte[] key = Base64.getDecoder().decode(encodedKey + "=");
            byte[] body = message.getBytes(StandardCharsets.UTF_8),
                    scope = receiver.getBytes(StandardCharsets.UTF_8),
                    random = new byte[16];
            new SecureRandom().nextBytes(random);
            int length = 20 + body.length + scope.length, padding = 32 - length % 32;
            ByteBuffer plain = ByteBuffer.allocate(length + padding);
            plain.put(random).putInt(body.length).put(body).put(scope);
            while (plain.hasRemaining()) plain.put((byte) padding);
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOf(key, 16)));
            return Base64.getEncoder().encodeToString(cipher.doFinal(plain.array()));
        } catch (Exception exception) {
            throw DirectoryMappingService.invalid();
        }
    }

    static void feishuSignature(
            String timestamp, String nonce, String encryptKey, String body, String actual) {
        timestamp(timestamp);
        try {
            String expected =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    (timestamp + nonce + encryptKey + body)
                                                            .getBytes(StandardCharsets.UTF_8)));
            check(expected, actual);
        } catch (Exception exception) {
            throw DirectoryMappingService.invalid();
        }
    }

    static String decryptFeishu(String encrypted, String encryptKey) {
        try {
            byte[]
                    key =
                            MessageDigest.getInstance("SHA-256")
                                    .digest(encryptKey.getBytes(StandardCharsets.UTF_8)),
                    data = Base64.getDecoder().decode(encrypted);
            if (data.length < 32) throw DirectoryMappingService.invalid();
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOf(data, 16)));
            return new String(
                    cipher.doFinal(Arrays.copyOfRange(data, 16, data.length)),
                    StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw DirectoryMappingService.invalid();
        }
    }
}
