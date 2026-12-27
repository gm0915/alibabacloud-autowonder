package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import okhttp3.*;
import org.apache.commons.compress.archivers.tar.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Exact versions from the configured TLS registry, with complete npm archive integrity. */
@Component
public class NpmRuntimeReleaseReader {
    static final long METADATA_LIMIT = 1024 * 1024;
    static final String REGISTRY_KEY_ID = "npm-integrity-v1";
    static final String DEFAULT_REGISTRY = "https://registry.npmjs.org";
    private static final long ARCHIVE_LIMIT = 512L * 1024 * 1024;
    private static final long EXPANDED_LIMIT = 1024L * 1024 * 1024;
    private static final String NUMBER = "(?:0|[1-9][0-9]*)";
    static final String VERSION = NUMBER + "\\." + NUMBER + "\\." + NUMBER
            + "(?:-(?:" + NUMBER + "|[0-9]*[A-Za-z-][0-9A-Za-z-]*)(?:\\.(?:" + NUMBER
            + "|[0-9]*[A-Za-z-][0-9A-Za-z-]*))*)?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?";
    private final String registry, gateway, publicKeyFile;
    private final Fetch fetch;
    private final Semaphore downloads = new Semaphore(2);
    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    @FunctionalInterface
    interface Fetch { InputStream open(URI uri) throws IOException; }

    /** Explicit file catalogs are selected by RuntimeReleaseController. Gateway/key are legacy only. */
    @Autowired
    public NpmRuntimeReleaseReader(
            @Value("${autowonder.runtime.managed-npm-registry:https://registry.npmjs.org}") String registry,
            @Value("${autowonder.runtime.managed-artifact-base-url:}") String gateway,
            @Value("${autowonder.runtime.managed-signing-public-key-file:}") String publicKeyFile) {
        this(registry, gateway, publicKeyFile, httpFetch());
    }

    NpmRuntimeReleaseReader(String registry, String gateway, String publicKeyFile, Fetch fetch) {
        this.registry = registry.isBlank() ? DEFAULT_REGISTRY : base(registry);
        this.gateway = gateway.isBlank() ? "" : base(gateway);
        this.publicKeyFile = publicKeyFile;
        this.fetch = fetch;
    }

    public boolean enabled() { return !registry.isBlank(); }

    public RuntimeReleaseController.SignedManifest byRelease(String version, String os, String arch) {
        return read(version, os, arch).manifest();
    }

    private record Release(RuntimeReleaseController.SignedManifest manifest, URI tarball,
            byte[] integrity, JsonNode bakedManifest, String name, String version) {}

    private Release read(String version, String os, String arch) {
        target(version, os, arch);
        if (!enabled())
            throw new ManagedCompatibilityGate.Unavailable("npm release reader is not configured");
        String shortName = "autowonder-managed-" + os + "-" + arch;
        String name = "@alicloud/" + shortName;
        URI metadataURL = URI.create(registry + "/@alicloud%2F" + shortName + "/" + version);
        JsonNode metadata;
        try (var input = fetch.open(metadataURL)) {
            metadata = json.readTree(bounded(input, METADATA_LIMIT).readAllBytes());
        } catch (IOException e) {
            throw new ManagedCompatibilityGate.Unavailable("npm release metadata unavailable");
        }
        require(metadata != null && metadata.isObject()
                && name.equals(metadata.path("name").textValue())
                && version.equals(metadata.path("version").textValue()), "npm release identity mismatch");
        try {
            JsonNode manifestNode=metadata.path("autowonderManifest");
            if(REGISTRY_KEY_ID.equals(manifestNode.path("keyId").textValue())) validateRegistryManifest(manifestNode);
            var manifest = json.treeToValue(manifestNode, RuntimeReleaseController.SignedManifest.class);
            require(manifest != null, "npm manifest missing");
            var unsigned = new RuntimeReleaseController.UnsignedManifest(manifest.schema(), manifest.releaseKey(),
                    manifest.os(), manifest.arch(), manifest.artifactURL(), manifest.digest(), manifest.entrypoint(),
                    manifest.bootstrapABI(), manifest.keyId(), manifest.components());
            RuntimeReleaseController.validate(unsigned);
            require(version.equals(manifest.releaseKey()) && os.equals(manifest.os()) && arch.equals(manifest.arch()),
                    "npm manifest target mismatch");
            String path = RuntimeReleaseController.portableArtifactPath(version, os, arch);
            boolean registryTrust=REGISTRY_KEY_ID.equals(manifest.keyId());
            if(registryTrust) {
                require(path.equals(manifest.artifactURL()),"npm manifest artifact location mismatch");
            } else {
                require(!publicKeyFile.isBlank(),"legacy npm signing key must be explicitly configured");
                require(path.equals(manifest.artifactURL())
                        || (!gateway.isBlank() && (gateway + path).equals(manifest.artifactURL())),
                        "npm manifest artifact location mismatch");
                var verifier = Signature.getInstance("Ed25519");
                verifier.initVerify(ManagedReleaseTrust.load(publicKeyFile));
                verifier.update(RuntimeReleaseController.signingBytes(unsigned));
                require(manifest.signature() != null && verifier.verify(Base64.getDecoder().decode(manifest.signature())),
                        "npm manifest signature mismatch");
            }
            String integrity=metadata.path("dist").path("integrity").textValue();
            byte[] expectedIntegrity=integrity==null && !registryTrust ? null : integrity(integrity);
            // Bind dist.tarball to this configured registry and exact package/version. Never follow
            // publisher URLs, redirects, alternate hosts, credentials, query strings or fragments.
            String expected = registry + "/" + name + "/-/" + shortName + "-" + version + ".tgz";
            require(expected.equals(metadata.path("dist").path("tarball").textValue()), "npm tarball location mismatch");
            return new Release(manifest, URI.create(expected),expectedIntegrity,
                    registryTrust?manifestNode:null,name,version);
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalArgumentException("invalid npm manifest", e);
        }
    }

    private static void validateRegistryManifest(JsonNode node) {
        require(node.isObject() && node.size()==10 && !node.has("signature"),"registry manifest must be unsigned");
        for(String field:List.of("schema","bootstrapABI"))
            require(node.path(field).isIntegralNumber() && node.path(field).canConvertToInt(),"invalid registry manifest integer");
        for(String field:List.of("releaseKey","os","arch","artifactURL","digest","entrypoint","keyId"))
            require(node.path(field).isTextual(),"invalid registry manifest string");
        JsonNode components=node.path("components");
        require(components.isArray() && !components.isEmpty() && components.size()<=10000,"invalid registry manifest components");
        for(JsonNode component:components)
            require(component.isObject() && component.size()==2 && component.path("path").isTextual()
                    && component.path("digest").isTextual(),"invalid registry manifest component");
    }

    private static byte[] integrity(String value) {
        require(value!=null && value.startsWith("sha512-"),"npm SHA512 integrity required");
        String encoded=value.substring(7);
        byte[] bytes=Base64.getDecoder().decode(encoded);
        require(bytes.length==64 && Base64.getEncoder().encodeToString(bytes).equals(encoded),"invalid npm integrity");
        return bytes;
    }

    record LocalPackage(RuntimeReleaseController.SignedManifest manifest, Artifact artifact) implements AutoCloseable {
        @Override public void close() throws IOException { artifact.close(); }
    }

    /** An ADMIN-selected upload is pinned by its complete outer SHA256 before this is called.
     * It is an instance-scoped distribution, never a registry recommendation. */
    LocalPackage verifyLocalPackage(byte[] archive, String version, String os, String arch) {
        target(version, os, arch);
        require(archive != null && archive.length > 0 && archive.length <= ARCHIVE_LIMIT, "invalid local npm archive size");
        if (!downloads.tryAcquire()) throw new ManagedCompatibilityGate.Unavailable("npm artifact reader busy");
        Path output = null;
        boolean transferred = false;
        try {
            JsonNode baked = null;
            try (var expanded = bounded(new GZIPInputStream(new ByteArrayInputStream(archive)), EXPANDED_LIMIT);
                    var tar = new TarArchiveInputStream(expanded)) {
                int entries = 0;
                for (TarArchiveEntry entry; (entry = tar.getNextTarEntry()) != null;) {
                    require(++entries <= 10000, "npm archive has too many entries");
                    if (!"package/package.json".equals(entry.getName())) continue;
                    require(baked == null && entry.isFile() && !entry.isLink() && !entry.isSymbolicLink()
                            && !entry.isSparse() && entry.getSize() > 0 && entry.getSize() <= METADATA_LIMIT,
                            "invalid local npm metadata");
                    baked = json.readTree(bounded(tar, METADATA_LIMIT).readAllBytes());
                }
            }
            String name = "@alicloud/autowonder-managed-" + os + "-" + arch;
            require(baked != null && baked.isObject() && name.equals(baked.path("name").textValue())
                    && version.equals(baked.path("version").textValue()), "local npm package target mismatch");
            var manifestNode = baked.path("autowonderManifest");
            validateRegistryManifest(manifestNode);
            var manifest = json.treeToValue(manifestNode, RuntimeReleaseController.SignedManifest.class);
            RuntimeReleaseController.validate(new RuntimeReleaseController.UnsignedManifest(manifest.schema(),
                    manifest.releaseKey(), manifest.os(), manifest.arch(), manifest.artifactURL(), manifest.digest(),
                    manifest.entrypoint(), manifest.bootstrapABI(), manifest.keyId(), manifest.components()));
            require(REGISTRY_KEY_ID.equals(manifest.keyId()) && manifest.signature() == null
                    && version.equals(manifest.releaseKey()) && os.equals(manifest.os()) && arch.equals(manifest.arch()),
                    "local npm manifest target mismatch");
            output = Files.createTempFile("autowonder-local-runtime-", ".tar.gz");
            unpack(new ByteArrayInputStream(archive), output,
                    new Release(manifest, null, null, manifestNode, name, version));
            var result = new LocalPackage(manifest, new Artifact(output, downloads));
            transferred = true;
            return result;
        } catch (IOException failure) {
            throw new IllegalArgumentException("invalid local npm package", failure);
        } finally {
            if (!transferred) {
                try { if (output != null) Files.deleteIfExists(output); }
                catch (IOException failure) { throw new IllegalStateException("local package cleanup failed", failure); }
                finally { downloads.release(); }
            }
        }
    }

    /** No bytes escape until outer integrity, baked metadata and inner digest have all matched. */
    public Artifact artifact(String version, String os, String arch) {
        if (!downloads.tryAcquire()) throw new ManagedCompatibilityGate.Unavailable("npm artifact reader busy");
        Path output = null;
        boolean transferred = false;
        try {
            Release release = read(version, os, arch);
            output = Files.createTempFile("autowonder-runtime-artifact-", ".tar.gz");
            MessageDigest outer=MessageDigest.getInstance("SHA-512");
            try (var input = new DigestInputStream(bounded(fetch.open(release.tarball()),ARCHIVE_LIMIT),outer)) {
                // gzip/tar may stop early or buffer beyond EOF. Keep the raw stream open and drain
                // it after unpack so trailing bytes are included in the registry's SHA512 digest.
                unpack(new FilterInputStream(input) { @Override public void close() {} }, output, release);
                input.transferTo(OutputStream.nullOutputStream());
            }
            require(release.integrity()==null || MessageDigest.isEqual(release.integrity(),outer.digest()),
                    "npm archive integrity mismatch");
            var artifact = new Artifact(output, downloads);
            transferred = true;
            return artifact;
        } catch (IOException e) {
            throw new ManagedCompatibilityGate.Unavailable("npm runtime artifact unavailable");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("npm integrity unavailable",e);
        } finally {
            if (!transferred) {
                try { if (output != null) Files.deleteIfExists(output); }
                catch (IOException e) { throw new IllegalStateException("npm artifact cleanup failed", e); }
                finally { downloads.release(); }
            }
        }
    }

    private void unpack(InputStream input, Path output, Release release) {
        try (var expanded = bounded(new GZIPInputStream(input), EXPANDED_LIMIT);
                var tar = new TarArchiveInputStream(expanded)) {
            boolean found = false;
            boolean metadataFound = false;
            int entries = 0;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                require(++entries <= 10000, "npm archive has too many entries");
                if (release.bakedManifest()!=null && "package/package.json".equals(entry.getName())) {
                    require(!metadataFound && entry.isFile() && !entry.isLink() && !entry.isSymbolicLink()
                            && !entry.isSparse() && entry.getSize()>0 && entry.getSize()<=METADATA_LIMIT,
                            "invalid npm package metadata member");
                    metadataFound=true;
                    byte[] bytes=bounded(tar,METADATA_LIMIT).readAllBytes();
                    require(bytes.length==entry.getSize(),"truncated npm package metadata");
                    JsonNode baked=json.readTree(bytes);
                    require(baked!=null && baked.isObject() && release.name().equals(baked.path("name").textValue())
                            && release.version().equals(baked.path("version").textValue())
                            && release.bakedManifest().equals(baked.path("autowonderManifest")),"npm baked manifest mismatch");
                    continue;
                }
                if (!"package/runtime.tar.gz".equals(entry.getName())) continue;
                require(!found && entry.isFile() && !entry.isLink() && !entry.isSymbolicLink()
                        && !entry.isSparse() && entry.getSize() > 0 && entry.getSize() <= ARCHIVE_LIMIT,
                        "invalid npm runtime archive member");
                found = true;
                try (var file = new DigestOutputStream(Files.newOutputStream(output), digest)) {
                    long copied = bounded(tar, ARCHIVE_LIMIT).transferTo(file);
                    require(copied == entry.getSize(), "truncated npm runtime archive");
                }
            }
            expanded.transferTo(OutputStream.nullOutputStream());
            require(release.bakedManifest()==null || metadataFound,"npm baked manifest missing");
            require(found && release.manifest().digest().equals(HexFormat.of().formatHex(digest.digest())),
                    "npm runtime archive digest mismatch");
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalArgumentException("invalid npm runtime archive", e);
        }
    }

    public static final class Artifact implements AutoCloseable {
        private final Path path;
        private final Semaphore downloads;
        private final AtomicBoolean closed = new AtomicBoolean();
        private Artifact(Path path, Semaphore downloads) { this.path = path; this.downloads = downloads; }
        public Path path() { return path; }
        @Override public void close() throws IOException {
            if (closed.compareAndSet(false, true)) {
                try { Files.deleteIfExists(path); } finally { downloads.release(); }
            }
        }
    }

    static void target(String version, String os, String arch) {
        require(version != null && version.length() <= 128 && version.matches(VERSION), "exact npm version required");
        require(os != null && Set.of("linux", "darwin", "windows").contains(os)
                && arch != null && Set.of("amd64", "arm64").contains(arch), "unsupported npm runtime platform");
    }

    private static String base(String value) {
        URI uri = URI.create(RuntimeBootstrapCatalog.secureURL(value));
        require(uri.getHost() != null && uri.getUserInfo() == null
                && uri.getQuery() == null && uri.getFragment() == null && uri.normalize().equals(uri)
                && !uri.getRawPath().contains("%") && !uri.getRawPath().contains("//"), "npm reader requires an HTTPS base URL");
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static Fetch httpFetch() {
        var client = new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .connectTimeout(Duration.ofSeconds(10)).readTimeout(Duration.ofSeconds(60))
                .callTimeout(Duration.ofMinutes(5)).build();
        return uri -> {
            Response response = client.newCall(new Request.Builder().url(uri.toString())
                    .header("Accept", "application/json, application/octet-stream")
                    .header("Accept-Encoding", "identity").build()).execute();
            if (response.code() != 200 || response.body() == null) {
                response.close();
                throw new IOException("npm registry request failed");
            }
            return response.body().byteStream();
        };
    }

    private static InputStream bounded(InputStream input, long limit) {
        return new FilterInputStream(input) {
            long remaining = limit;
            @Override public int read() throws IOException {
                int value = in.read();
                if (value >= 0) require(remaining-- > 0, "npm reader input exceeds bound");
                return value;
            }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                int count = in.read(bytes, offset, (int) Math.min(length, remaining + 1));
                if (count > 0) { remaining -= count; require(remaining >= 0, "npm reader input exceeds bound"); }
                return count;
            }
            @Override public long skip(long count) throws IOException {
                byte[] buffer = new byte[8192];
                long skipped = 0;
                while (skipped < count) {
                    int read = read(buffer, 0, (int) Math.min(buffer.length, count - skipped));
                    if (read < 0) break;
                    skipped += read;
                }
                return skipped;
            }
        };
    }

    private static void require(boolean condition, String diagnostic) {
        if (!condition) throw new IllegalArgumentException(diagnostic);
    }
}
