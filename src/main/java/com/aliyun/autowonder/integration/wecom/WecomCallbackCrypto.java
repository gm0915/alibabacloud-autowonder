package com.aliyun.autowonder.integration.wecom;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;

/** WeCom internal smart bots use an empty receiveId for both URL verification and messages. */
public final class WecomCallbackCrypto {
    private static final int PREFIX = 16;
    private static final int HEADER = PREFIX + Integer.BYTES;
    private static final int PAD_BLOCK = 32; // WeCom pads to 32 bytes, twice the AES block size.
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String token;
    private final SecretKeySpec key;
    private final IvParameterSpec iv;

    public WecomCallbackCrypto(String token, String encodingAesKey) {
        if (token == null || token.isBlank() || encodingAesKey == null || encodingAesKey.length() != 43) {
            throw new IllegalArgumentException();
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encodingAesKey + "=");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException();
        }
        if (bytes.length != 32) {
            throw new IllegalArgumentException();
        }
        this.token = token;
        this.key = new SecretKeySpec(bytes, "AES");
        this.iv = new IvParameterSpec(bytes, 0, 16);
    }

    public String decrypt(String signature, String timestamp, String nonce, String encrypted) {
        try {
            if (signature == null || encrypted == null || encrypted.isBlank()
                    || !MessageDigest.isEqual(sign(timestamp, nonce, encrypted).getBytes(UTF_8),
                            signature.getBytes(UTF_8))) {
                throw new IllegalArgumentException();
            }
            byte[] ciphertext = Base64.getDecoder().decode(encrypted);
            if (ciphertext.length == 0 || ciphertext.length % PAD_BLOCK != 0) {
                throw new IllegalArgumentException();
            }
            byte[] frame = crypt(Cipher.DECRYPT_MODE, ciphertext);
            int pad = Byte.toUnsignedInt(frame[frame.length - 1]);
            if (pad < 1 || pad > PAD_BLOCK || frame.length - pad <= HEADER) {
                throw new IllegalArgumentException();
            }
            for (int i = frame.length - pad; i < frame.length; i++) {
                if (frame[i] != pad) {
                    throw new IllegalArgumentException();
                }
            }
            int length = ByteBuffer.wrap(frame).getInt(PREFIX);
            if (length != frame.length - pad - HEADER) {
                throw new IllegalArgumentException();
            }
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(frame, HEADER, length)).toString();
        } catch (GeneralSecurityException | CharacterCodingException | IllegalArgumentException e) {
            throw new IllegalArgumentException();
        }
    }

    public String encrypt(String plaintext, String timestamp, String nonce) {
        if (plaintext == null || plaintext.isEmpty()) {
            throw new IllegalArgumentException();
        }
        try {
            long seconds = Long.parseLong(timestamp);
            ByteBuffer message = UTF_8.newEncoder().encode(CharBuffer.wrap(plaintext));
            int length = HEADER + message.remaining();
            int pad = PAD_BLOCK - length % PAD_BLOCK;
            byte[] prefix = new byte[PREFIX];
            RANDOM.nextBytes(prefix);
            byte[] frame = new byte[length + pad];
            ByteBuffer.wrap(frame).put(prefix).putInt(message.remaining()).put(message);
            Arrays.fill(frame, length, frame.length, (byte) pad);
            String encrypted = Base64.getEncoder().encodeToString(crypt(Cipher.ENCRYPT_MODE, frame));
            return JsonNodeFactory.instance.objectNode()
                    .put("encrypt", encrypted)
                    .put("msgsignature", sign(Long.toString(seconds), nonce, encrypted))
                    .put("timestamp", seconds)
                    .put("nonce", nonce)
                    .toString();
        } catch (GeneralSecurityException | CharacterCodingException | IllegalArgumentException e) {
            throw new IllegalArgumentException();
        }
    }

    private byte[] crypt(int mode, byte[] data) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(mode, key, iv);
        return cipher.doFinal(data);
    }

    private String sign(String timestamp, String nonce, String encrypted) throws GeneralSecurityException {
        if (timestamp == null || timestamp.isBlank() || nonce == null || nonce.isBlank()) {
            throw new IllegalArgumentException();
        }
        String[] values = {token, timestamp, nonce, encrypted};
        Arrays.sort(values);
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        for (String value : values) {
            digest.update(value.getBytes(UTF_8));
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
