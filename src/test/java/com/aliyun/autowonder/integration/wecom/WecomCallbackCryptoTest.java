package com.aliyun.autowonder.integration.wecom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WecomCallbackCryptoTest {
    // Independent OpenSSL AES-256-CBC vectors, key bytes 0..31 and prefix "0123456789abcdef".
    private static final String KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";
    private static final String TOKEN = "sampleToken";
    private static final String TIME = "1701234567";
    private static final String NONCE = "009888";
    private static final String ECHO = "4j/AuRx71kQlxVlzbpsMWIlYG5AVUQ9dloGkHkq5+3s25od8CCC+7bhw6RLcOTZv/KLI8c9/HqL/BpiP4qjVmQ==";
    private static final String SIGNATURE = "f940f5d5267bce95cc77732149d7de6681e02fd8";
    private final WecomCallbackCrypto crypto = new WecomCallbackCrypto(TOKEN, KEY);

    @Test
    void decryptsAnEchoWithAFullBlockOfPaddingAndNoReceiverId() {
        assertEquals("012345678901", crypto.decrypt(SIGNATURE, TIME, NONCE, ECHO));
    }

    @Test
    void decryptsAnExternalMessageUsingItsUtf8ByteLength() {
        String ciphertext = "4j/AuRx71kQlxVlzbpsMWPbion8mvpYp+Zs4dBa3APhlxAzPtGq1JtoF5O55eCqe"
                + "f8iKIbtRqiCJ1lgnNLfIF0W/gsn6Jgd4TAl/+aewFaCDZwjn25oSUtce5OTSld2D";
        String expected = """
                {"aibotid":"bot","msgtype":"text","text":{"content":"测试😃"}}""";
        assertEquals(expected, crypto.decrypt("82a7a61f45590b8dee66ba9b92fe49e06fb863e6", TIME, NONCE, ciphertext));
    }

    @Test
    void signsAnEncryptedStreamReplyWithNumericTimeAndTheOriginalNonce() throws Exception {
        String reply = """
                {"msgtype":"stream","stream":{"id":"s","finish":true,"content":"已完成"}}""";
        ObjectMapper json = new ObjectMapper();
        JsonNode envelope = json.readTree(crypto.encrypt(reply, TIME, NONCE));
        assertEquals(4, envelope.size());
        assertTrue(envelope.path("timestamp").isIntegralNumber());
        assertEquals(TIME, envelope.path("timestamp").asText());
        assertEquals(NONCE, envelope.path("nonce").textValue());
        String ciphertext = envelope.path("encrypt").textValue();
        assertEquals(32 * ((20 + reply.getBytes(UTF_8).length) / 32 + 1), Base64.getDecoder().decode(ciphertext).length);
        assertEquals(sign(ciphertext), envelope.path("msgsignature").textValue());
        assertEquals(reply, crypto.decrypt(sign(ciphertext), TIME, NONCE, ciphertext));
        assertNotEquals(ciphertext, json.readTree(crypto.encrypt(reply, TIME, NONCE)).path("encrypt").textValue());
    }

    @Test
    void rejectsTamperingAndMissingSignatureInputs() {
        rejects(() -> crypto.decrypt(null, TIME, NONCE, ECHO));
        rejects(() -> crypto.decrypt("0".repeat(40), TIME, NONCE, ECHO));
        rejects(() -> crypto.decrypt(SIGNATURE, TIME + "0", NONCE, ECHO));
        rejects(() -> crypto.decrypt(SIGNATURE, TIME, "9888", ECHO));
        rejects(() -> crypto.decrypt(SIGNATURE, TIME, NONCE, "a" + ECHO.substring(1)));
        rejects(() -> new WecomCallbackCrypto("other", KEY).decrypt(SIGNATURE, TIME, NONCE, ECHO));
        rejects(() -> crypto.encrypt("{}", "bad-time", NONCE));
        rejects(() -> crypto.encrypt("{}", TIME, ""));
    }

    @Test
    void rejectsMissingTokenAndInvalidEncodingKeys() {
        rejects(() -> new WecomCallbackCrypto(" ", KEY));
        rejects(() -> new WecomCallbackCrypto(TOKEN, null));
        rejects(() -> new WecomCallbackCrypto(TOKEN, KEY + "="));
        rejects(() -> new WecomCallbackCrypto(TOKEN, "!".repeat(43)));
    }

    @Test
    void rejectsMissingTokenBlankCiphertextAndEmptyPlaintexts() {
        rejects(() -> new WecomCallbackCrypto(null, KEY));
        rejects(() -> crypto.decrypt(SIGNATURE, TIME, NONCE, null));
        rejects(() -> crypto.decrypt(SIGNATURE, TIME, NONCE, "   "));
        rejects(() -> crypto.encrypt(null, TIME, NONCE));
        rejects(() -> crypto.encrypt("", TIME, NONCE));
        rejects(() -> crypto.encrypt("{}", null, NONCE));
        rejects(() -> crypto.encrypt("{}", " ", NONCE));
        rejects(() -> crypto.encrypt("{}", TIME, null));
        rejects(() -> crypto.encrypt("{}", TIME, " "));
    }

    @Test
    void rejectsSignedPayloadsWithMalformedFramingWithoutLeakingTheReason() {
        for (String ciphertext : new String[] {
                "invalid!", // non-Base64
                "AA==", // truncated
                "4j/AuRx71kQlxVlzbpsMWECJ/TDUqlevyuTFE8oEm3ED8wb22ubsMeoX4ZUcspMn", // 48 bytes
                "4j/AuRx71kQlxVlzbpsMWJoT7toK4xZUGpYhJ30OB/M=", // inconsistent padding
                "4j/AuRx71kQlxVlzbpsMWGWMcVwYWpoQgGpbQxMLTEA=", // zero padding
                "4j/AuRx71kQlxVlzbpsMWJXt9Gyi+HRVB1guZS2Dy/BQ7xyg5BsY2Ps02BwlgW/SnOxpxpjKceABBls4Gu1Q7w==", // 33 padding bytes
                "4j/AuRx71kQlxVlzbpsMWIQQklhcdQLA+sDG3pizXmU=", // length 0xffffffff
                "4j/AuRx71kQlxVlzbpsMWPA/ZOP1bJ2TBTMSJsDFEiY=", // length exceeds data
                "4j/AuRx71kQlxVlzbpsMWP4t+LA1LBig1BYuBmKhNGc=", // nonempty receiveId
                "4j/AuRx71kQlxVlzbpsMWMu5Dj6BV1TvjHz87Icngkw=" // malformed UTF-8
        }) {
            rejects(() -> crypto.decrypt(sign(ciphertext), TIME, NONCE, ciphertext));
        }
    }

    private static String sign(String ciphertext) throws Exception {
        String input = String.join("", Stream.of(NONCE, TIME, TOKEN, ciphertext).sorted().toList());
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(input.getBytes(UTF_8)));
    }

    private static void rejects(Executable call) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, call);
        assertNull(failure.getMessage());
        assertNull(failure.getCause());
    }
}
