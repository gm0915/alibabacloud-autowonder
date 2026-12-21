package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.*;

/**
 * Local trusted release catalog. No network key discovery and no mutable recommendation in a
 * pending operation.
 */
@Component
public class RuntimeReleaseController {
    @JsonPropertyOrder({
        "schema",
        "releaseKey",
        "os",
        "arch",
        "artifactURL",
        "digest",
        "entrypoint",
        "bootstrapABI",
        "keyId",
        "components"
    })
    public record UnsignedManifest(
            int schema,
            String releaseKey,
            String os,
            String arch,
            String artifactURL,
            String digest,
            String entrypoint,
            int bootstrapABI,
            String keyId,
            List<ComponentDigest> components) {}

    public record ComponentDigest(String path, String digest) {}

    public record SignedManifest(
            int schema,
            String releaseKey,
            String os,
            String arch,
            String artifactURL,
            String digest,
            String entrypoint,
            int bootstrapABI,
            String keyId,
            List<ComponentDigest> components,
            String signature) {}

    private final String catalogFile, keyFile;
    private final NpmRuntimeReleaseReader npm;
    private final ObjectMapper json = new ObjectMapper();

    public RuntimeReleaseController(
            String catalogFile, String keyFile) {
        this(catalogFile, keyFile, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RuntimeReleaseController(
            @Value("${autowonder.runtime.managed-release-catalog:}") String catalogFile,
            @Value("${autowonder.runtime.managed-signing-key-file:}") String keyFile,
            NpmRuntimeReleaseReader npm) {
        this.catalogFile = catalogFile;
        this.keyFile = keyFile;
        this.npm = npm;
    }

    @Value("${autowonder.runtime.new-runtime-recommended-version:0.4.15}")
    private String managedRecommendedVersion = "0.4.15";

    boolean usesNpmRegistry() {
        return catalogFile.isBlank() && npm != null && npm.enabled();
    }

    public String recommendedVersion() {
        return managedRecommendedVersion;
    }

    public SignedManifest recommended(String os, String arch) {
        return byRelease(managedRecommendedVersion, os, arch);
    }

    public SignedManifest exact(String release, String digest, String os, String arch) {
        return resolve(release, digest, os, arch);
    }

    public SignedManifest byRelease(String release, String os, String arch) {
        if (release == null || release.isBlank())
            throw new IllegalArgumentException("explicit release required");
        return resolve(release, null, os, arch);
    }

    // The operation persisted this signed value when its immutable target was acquired.
    // Return that exact value; recommendation/catalog rotation cannot rewrite a repair.
    public SignedManifest validateRepairManifest(SignedManifest m, String release, String digest, String os, String arch) {
        if (m == null || !Objects.equals(release, m.releaseKey()) || !Objects.equals(digest, m.digest())
                || !Objects.equals(os, m.os()) || !Objects.equals(arch, m.arch())
                || (NpmRuntimeReleaseReader.REGISTRY_KEY_ID.equals(m.keyId())
                        ? !usesNpmRegistry() || m.signature()!=null
                        : m.signature() == null || Base64.getDecoder().decode(m.signature()).length != 64))
            throw new IllegalStateException("frozen repair manifest mismatch");
        validate(new UnsignedManifest(m.schema(), m.releaseKey(), m.os(), m.arch(), m.artifactURL(),
                m.digest(), m.entrypoint(), m.bootstrapABI(), m.keyId(), m.components()));
        return m;
    }

    private SignedManifest resolve(String release, String digest, String os, String arch) {
        if (usesNpmRegistry()) {
            SignedManifest manifest = npm.byRelease(release, os, arch);
            if (digest != null && !digest.equals(manifest.digest()))
                throw new IllegalArgumentException("npm release digest mismatch");
            return manifest;
        }
        if (catalogFile.isBlank() || keyFile.isBlank())
            throw new ManagedCompatibilityGate.Unavailable("managed release catalog unavailable");
        try {
            if (Files.size(Path.of(catalogFile)) > 1024 * 1024)
                throw new IllegalArgumentException("catalog too large");
            byte[] bytes = Files.readAllBytes(Path.of(catalogFile));
            if (bytes.length > 1024 * 1024) throw new IllegalArgumentException("catalog too large");
            UnsignedManifest[] entries = json.readValue(bytes, UnsignedManifest[].class);
            List<UnsignedManifest> matches = new ArrayList<>();
            for (UnsignedManifest m : entries)
                if (Objects.equals(os, m.os)
                        && Objects.equals(arch, m.arch)
                        && (release == null || release.equals(m.releaseKey))
                        && (digest == null || digest.equals(m.digest))) matches.add(m);
            if (matches.isEmpty()) throw new IllegalArgumentException("release not authorized");
            if ((release != null || digest != null) && matches.size() != 1)
                throw new IllegalArgumentException("ambiguous release target");
            PrivateKey key =
                    KeyFactory.getInstance("Ed25519")
                            .generatePrivate(
                                    new PKCS8EncodedKeySpec(Files.readAllBytes(Path.of(keyFile))));
            return sign(matches.get(0), key);
        } catch (java.io.IOException | GeneralSecurityException e) {
            throw new ManagedCompatibilityGate.Unavailable("managed release catalog unavailable");
        }
    }

    public static byte[] signingBytes(UnsignedManifest m) {
        try {
            // Go encoding/json Marshal's default HTML and line separator escaping is part of schema
            // 1.
            String bytes =
                    new ObjectMapper()
                            .writeValueAsString(m)
                            .replace("&", "\\u0026")
                            .replace("<", "\\u003c")
                            .replace(">", "\\u003e")
                            .replace("\u2028", "\\u2028")
                            .replace("\u2029", "\\u2029");
            return bytes.getBytes(StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("invalid manifest", e);
        }
    }

    public static SignedManifest sign(UnsignedManifest m, PrivateKey key) {
        validate(m);
        if (NpmRuntimeReleaseReader.REGISTRY_KEY_ID.equals(m.keyId()))
            throw new IllegalArgumentException("registry manifest must be unsigned");
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key);
            s.update(signingBytes(m));
            return new SignedManifest(
                    m.schema,
                    m.releaseKey,
                    m.os,
                    m.arch,
                    m.artifactURL,
                    m.digest,
                    m.entrypoint,
                    m.bootstrapABI,
                    m.keyId,
                    List.copyOf(m.components),
                    Base64.getEncoder().encodeToString(s.sign()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("manifest signing unavailable", e);
        }
    }

    static void validate(UnsignedManifest m) {
        if (m.schema != 1
                || m.bootstrapABI != 1
                || m.releaseKey == null
                || m.releaseKey.isBlank()
                || m.keyId == null
                || m.keyId.isBlank()
                || m.os == null
                || m.arch == null
                || !digest(m.digest)
                || !safe(m.entrypoint)
                || m.components == null
                || m.components.isEmpty()
                || m.components.size() > 10000)
            throw new IllegalArgumentException("invalid manifest");
        if (m.artifactURL == null) throw new IllegalArgumentException("invalid artifact URL");
        java.net.URI u = java.net.URI.create(m.artifactURL);
        if (NpmRuntimeReleaseReader.REGISTRY_KEY_ID.equals(m.keyId()) && u.isAbsolute())
            throw new IllegalArgumentException("registry manifest requires portable artifact path");
        if (!u.isAbsolute()) {
            if (!portableArtifactPath(m.releaseKey, m.os, m.arch).equals(m.artifactURL))
                throw new IllegalArgumentException("invalid portable artifact path");
        } else if (u.getHost() == null || u.getUserInfo() != null
                || !Set.of("https", "http").contains(u.getScheme())) {
            throw new IllegalArgumentException("invalid artifact URL");
        }
        Set<String> paths = new HashSet<>();
        for (ComponentDigest c : m.components)
            if (c == null || !safe(c.path) || !digest(c.digest) || !paths.add(c.path))
                throw new IllegalArgumentException("invalid components");
        if (!paths.contains(m.entrypoint))
            throw new IllegalArgumentException("entrypoint not pinned");
    }

    static String portableArtifactPath(String version, String os, String arch) {
        NpmRuntimeReleaseReader.target(version, os, arch);
        return "/api/runtime-artifacts/" + os + "/" + arch + "/" + version;
    }

    private static boolean digest(String s) {
        return s != null && s.matches("[0-9a-f]{64}");
    }

    private static boolean safe(String s) {
        return s != null
                && !s.isBlank()
                && !s.startsWith("/")
                && !s.contains("\\")
                && !s.contains(":")
                && !s.contains("\0")
                && !s.equals(".")
                && !s.equals("..")
                && !s.equals(".bootstrap-manifest.json")
                && Arrays.stream(s.split("/", -1))
                        .noneMatch(v -> v.isEmpty() || v.equals(".") || v.equals(".."));
    }
}
