package com.aliyun.autowonder.security.crypto;

import java.security.SecureRandom;
import java.util.Base64;

/** Exercise the production envelope with a fresh key isolated to each test fixture. */
public final class TestSecretCrypto {
    private TestSecretCrypto() {}

    public static SecretCrypto create() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new AesGcmSecretCrypto(Base64.getEncoder().encodeToString(key));
    }
}
