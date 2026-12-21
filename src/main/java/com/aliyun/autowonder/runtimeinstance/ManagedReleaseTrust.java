package com.aliyun.autowonder.runtimeinstance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Compatibility only: signed distributions require an explicit operator-owned trust file. */
final class ManagedReleaseTrust {
    private ManagedReleaseTrust() {}

    static PublicKey load(String override) throws IOException, GeneralSecurityException {
        if(override.isBlank()) throw new IllegalArgumentException("legacy signing public key file required");
        try (var input = Files.newInputStream(Path.of(override))) {
            byte[] bytes = input.readNBytes(16385);
            if (bytes.length > 16384) throw new IllegalArgumentException("trusted key exceeds bound");
            String pem = new String(bytes, StandardCharsets.UTF_8);
            byte[] der = Base64.getDecoder().decode(pem.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", ""));
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
        }
    }
}
