package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;
import java.util.jar.JarFile;

/** Read-only diagnostics at the existing local release owner's trust boundary.
 * The sidecar is an offline acceptance projection, not a signature or an admission grant. */
@Component
public class RuntimeQualificationCatalog {
    static final List<String> GROUPS = List.of("defaultLocalLifecycle", "defaultNeutralPath", "explicitMigrationProfile");
    private static final int LIMIT = 1024 * 1024;
    private final Path catalog;
    private final Supplier<Optional<String>> actualArtifact;
    private final ObjectMapper json = new ObjectMapper().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private volatile Cache cache;
    private record Stamp(Object key, long size, java.nio.file.attribute.FileTime modified) {}
    private record Cache(Stamp catalogStamp, Stamp sidecarStamp, List<JsonNode> manifests,
                         Map<String, JsonNode> profiles, Map<String, JsonNode> entries, String artifact) {}

    @org.springframework.beans.factory.annotation.Autowired
    public RuntimeQualificationCatalog(@Value("${autowonder.runtime.managed-release-catalog:}") String path) {
        this(path, ArtifactIdentity::get);
    }
    RuntimeQualificationCatalog(String path, Supplier<Optional<String>> actualArtifact) {
        catalog = localPath(path);
        this.actualArtifact = actualArtifact;
    }
    private static Path localPath(String value) {
        try { return value==null||value.isBlank()?null:Path.of(value); }
        catch (InvalidPathException unavailable) { return null; }
    }
    private static final class ArtifactIdentity {
        private static Optional<String> value = Optional.empty();
        private static Map<Path, String> metadata = Map.of();
        private static boolean initialized;
        static synchronized Optional<String> get() {
            if (initialized) {
                // Loaded JVM classes cannot be replaced by a later disk deployment.
                // Any source/dependency change invalidates this process until restart.
                if (value.isPresent() && !metadata.entrySet().stream().allMatch(e -> e.getValue().equals(fileSignature(e.getKey())))) value=Optional.empty();
                return value;
            }
            initialized=true;
            try {
                Map<Path,String> before = artifactMetadata();
                value = runningArtifact();
                Map<Path,String> after = artifactMetadata();
                if (!before.equals(after)) value=Optional.empty();
                metadata=after;
            } catch (Exception unknown) { value=Optional.empty(); metadata=Map.of(); }
            return value;
        }
    }
    public Set<String> qualifiedGroups(RuntimeInstanceDO instance) {
        try {
            Cache value = load();
            if (value == null) return Set.of();
            // The producer lists only genuinely fresh-installed supported candidates;
            // upgrade/rollback auxiliaries in the catalog acquire no implicit qualification.
            List<JsonNode> selected = value.manifests().stream().filter(m -> value.entries().keySet().stream().anyMatch(k -> k.startsWith(key(m,"")))).toList();
            if (instance != null) {
                // No recommendation fallback: an unobserved or ambiguous release is unknown.
                if (instance.getObservedRelease() == null || instance.getDesiredRelease() == null
                        || instance.getBootstrapManifest() == null) return Set.of();
                JsonNode boot = json.readTree(instance.getBootstrapManifest());
                Set<String> releases = new HashSet<>(List.of(instance.getObservedRelease(), instance.getDesiredRelease()));
                selected = selected.stream().filter(m -> releases.contains(m.path("releaseKey").asText())
                        && m.path("os").equals(boot.path("os")) && m.path("arch").equals(boot.path("arch"))).toList();
                if (selected.size() != releases.size()) return Set.of();
            }
            if (selected.isEmpty()) return Set.of();
            Set<String> result = new HashSet<>();
            for (String group : GROUPS) {
                boolean complete = true;
                for (JsonNode manifest : selected) {
                    List<JsonNode> profiles = value.profiles().values().stream().filter(p ->
                            p.path("os").equals(manifest.path("os")) && p.path("arch").equals(manifest.path("arch"))).toList();
                    if (profiles.isEmpty()) { complete = false; break; }
                    for (JsonNode profile : profiles) {
                        JsonNode entry = value.entries().get(key(manifest, profile.path("id").asText()));
                        if (entry == null || !entry.path("groups").path(group).asText().equals("PASS")) complete = false;
                    }
                }
                // Instance rows have no authenticated legacy-layout profile association. A
                // heartbeat/resourceSummary claim must not select an arbitrary tested layout.
                if (instance != null && group.equals("explicitMigrationProfile")) complete = false;
                if (complete) result.add(group);
            }
            return Set.copyOf(result);
        } catch (Exception unavailable) {
            return Set.of(); // Diagnostic absence/mismatch never changes existing business paths.
        }
    }
    private synchronized Cache load() throws Exception {
        if (catalog == null || !catalog.isAbsolute()) return null;
        Path sidecar = catalog.resolveSibling(catalog.getFileName()+".qualification.json");
        Stamp c = stamp(catalog), s = stamp(sidecar);
        String actual = actualArtifact.get().orElse(null);
        if (actual == null) return null;
        Cache previous = cache;
        if (previous != null && c.equals(previous.catalogStamp()) && s.equals(previous.sidecarStamp()) && actual.equals(previous.artifact())) return previous;
        byte[] catalogBytes = bounded(catalog), sidecarBytes = bounded(sidecar);
        JsonNode entries = diagnosticJson(catalogBytes), report = diagnosticJson(sidecarBytes);
        if (!entries.isArray() || entries.isEmpty() || entries.size() > 256
                || !report.path("schema").asText().equals("managed-qualification/v1")
                || !sha(catalogBytes).equals(report.path("catalogSha256").asText())
                || !actual.equals(report.path("platformArtifactSha256").asText())) return null;
        for (String field : List.of("platformSourceSnapshot", "runtimeSourceSnapshot", "selectionSha256"))
            if (!digest(report.path(field).asText())) return null;
        for (String field : List.of("platformSourceSha", "runtimeSourceSha"))
            if (!report.path(field).asText().matches("[0-9a-f]{40}")) return null;
        JsonNode profileRows = report.path("profiles"), evidenceRows = report.path("entries");
        if (!profileRows.isArray() || profileRows.isEmpty() || profileRows.size() > 16
                || !evidenceRows.isArray() || evidenceRows.isEmpty() || evidenceRows.size() > 256) return null;
        Map<String, JsonNode> profiles = new HashMap<>(), qualified = new HashMap<>();
        for (JsonNode profile : profileRows) {
            String id = profile.path("id").asText();
            if (!id.matches("[0-9a-f]{24}") || !profile.path("os").asText().equals("linux")
                    || !Set.of("amd64", "arm64").contains(profile.path("arch").asText())
                    || !Set.of("qoder", "qodercn").contains(profile.path("provider").asText())
                    || profile.path("cliVersion").asText().isBlank() || profile.path("cliVersion").asText().length() > 256
                    || profiles.put(id, profile) != null) return null;
            var plain = profile.deepCopy(); ((com.fasterxml.jackson.databind.node.ObjectNode)plain).remove("id");
            if (!sha(canonical(plain)).substring(0,24).equals(id)) return null;
        }
        List<JsonNode> manifests = new ArrayList<>(); Set<String> manifestKeys = new HashSet<>();
        for (JsonNode manifest : entries) {
            RuntimeReleaseController.validate(json.treeToValue(manifest, RuntimeReleaseController.UnsignedManifest.class));
            String identity = key(manifest, "");
            if (!manifestKeys.add(identity)) return null;
            manifests.add(manifest);
        }
        for (JsonNode evidence : evidenceRows) {
            JsonNode profile = profiles.get(evidence.path("profileId").asText());
            if (profile == null) return null;
            List<JsonNode> matches = manifests.stream().filter(m -> m.path("releaseKey").equals(evidence.path("releaseKey"))
                    && m.path("digest").equals(evidence.path("digest")) && m.path("os").equals(profile.path("os"))
                    && m.path("arch").equals(profile.path("arch"))).toList();
            if (matches.size() != 1) return null;
            JsonNode manifest = matches.get(0);
            if (!sha(canonical(manifest)).equals(evidence.path("manifestSha256").asText())) return null;
            List<String> workers = new ArrayList<>();
            for (JsonNode component : manifest.path("components"))
                if (component.path("path").asText().equals("autowonder-daemon")) workers.add(component.path("digest").asText());
            if (workers.size() != 1 || !workers.get(0).equals(evidence.path("workerSha256").asText())) return null;
            JsonNode hashes = evidence.path("reportSha256"), outcomes = evidence.path("groups");
            if (!hashes.isArray() || hashes.isEmpty() || hashes.size() > 256 || !outcomes.isObject() || outcomes.size() != 3) return null;
            for (JsonNode hash : hashes) if (!digest(hash.asText())) return null;
            for (String group : GROUPS) if (!Set.of("PASS", "NOT_RUN").contains(outcomes.path(group).asText())) return null;
            if (outcomes.path("explicitMigrationProfile").asText().equals("PASS")) {
                JsonNode migration = profile.path("migration");
                if (!migration.isObject() || migration.size() != 4) return null;
                for (String field : List.of("sourceVersion", "rollbackVersion", "rootLayout", "proxyScope"))
                    if (migration.path(field).asText().isBlank() || migration.path(field).asText().length() > 512) return null;
            }
            if (qualified.put(key(manifest, profile.path("id").asText()), evidence) != null) return null;
        }
        if (!c.equals(stamp(catalog)) || !s.equals(stamp(sidecar))) return null;
        cache = new Cache(c, s, List.copyOf(manifests), Map.copyOf(profiles), Map.copyOf(qualified), actual);
        return cache;
    }
    private JsonNode diagnosticJson(byte[] bytes) throws Exception {
        // File size alone does not bound recursive JSON tree processing.
        try (var parser=json.getFactory().createParser(bytes)) {
            int depth=0,tokens=0; com.fasterxml.jackson.core.JsonToken token;
            while((token=parser.nextToken())!=null) {
                if(++tokens>100000)throw new IllegalArgumentException("diagnostic token bound exceeded");
                if(token.isStructStart()&&++depth>32)throw new IllegalArgumentException("diagnostic depth bound exceeded");
                if(token.isStructEnd())depth--;
            }
        }
        return json.readTree(bytes);
    }
    private static String key(JsonNode m, String profile) {
        return m.path("releaseKey").asText()+"\0"+m.path("digest").asText()+"\0"+m.path("os").asText()+"\0"+m.path("arch").asText()+"\0"+profile;
    }
    private static Stamp stamp(Path path) throws Exception {
        BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!a.isRegularFile() || a.size() > LIMIT) throw new IllegalArgumentException("bounded regular diagnostic file required");
        return new Stamp(a.fileKey(), a.size(), a.lastModifiedTime());
    }
    private static byte[] bounded(Path path) throws Exception {
        try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(LIMIT+1);
            if (bytes.length > LIMIT) throw new IllegalArgumentException("diagnostic too large");
            return bytes;
        }
    }
    static byte[] canonical(JsonNode node) throws Exception {
        return new ObjectMapper().writeValueAsBytes(ordered(node));
    }
    private static Object ordered(JsonNode node) {
        if (node.isObject()) { Map<String,Object> map = new TreeMap<>(); node.fields().forEachRemaining(e -> map.put(e.getKey(), ordered(e.getValue()))); return map; }
        if (node.isArray()) { List<Object> list = new ArrayList<>(); node.forEach(n -> list.add(ordered(n))); return list; }
        if (node.isTextual()) return node.asText();
        if (node.isIntegralNumber()) return node.longValue();
        if (node.isBoolean()) return node.booleanValue();
        if (node.isNull()) return null;
        throw new IllegalArgumentException("unsupported diagnostic number");
    }
    private static boolean digest(String value) { return value.matches("[0-9a-f]{64}"); }
    static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    static Optional<String> runningArtifact() {
        try {
            var url = RuntimeQualificationCatalog.class.getProtectionDomain().getCodeSource().getLocation();
            if (url.getProtocol().equals("jar")) url = ((java.net.JarURLConnection)url.openConnection()).getJarFileURL();
            if (!url.getProtocol().equals("file")) return Optional.empty();
            Path source = Path.of(url.toURI());
            Path jar = source;
            if (Files.isDirectory(source)) {
                if (!source.endsWith(Path.of("application/BOOT-INF/classes"))) return Optional.empty();
                jar = source.getParent().getParent().getParent().resolve("auto-wonder.jar");
                if (Files.isSymbolicLink(jar)||!Files.isRegularFile(jar)||Files.size(jar)>512L*1024*1024
                        || !explodedMatches(source, jar) || !dependenciesMatch(source, jar)) return Optional.empty();
            }
            if (!jar.getFileName().toString().endsWith(".jar") || Files.isSymbolicLink(jar) || !Files.isRegularFile(jar) || Files.size(jar) > 512L*1024*1024) return Optional.empty();
            try (InputStream in = Files.newInputStream(jar)) {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[65536]; int n;
                while ((n = in.read(buffer)) >= 0) digest.update(buffer,0,n);
                return Optional.of(HexFormat.of().formatHex(digest.digest()));
            }
        } catch (Exception unknown) { return Optional.empty(); }
    }
    private static String fileSignature(Path path) {
        try { var a=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            return a.fileKey()+":"+a.size()+":"+a.lastModifiedTime()+":"+a.isDirectory()+":"+a.isSymbolicLink();
        } catch (Exception missing) { return "missing"; }
    }
    private static Map<Path,String> artifactMetadata() throws Exception {
        var url=RuntimeQualificationCatalog.class.getProtectionDomain().getCodeSource().getLocation();
        if(url.getProtocol().equals("jar"))url=((java.net.JarURLConnection)url.openConnection()).getJarFileURL();
        if(!url.getProtocol().equals("file"))return Map.of();
        Path source=Path.of(url.toURI()); Map<Path,String> result=new HashMap<>();
        if(Files.isDirectory(source)) {
            try(var paths=Files.walk(source)) {var it=paths.iterator();while(it.hasNext()) {
                Path p=it.next(); if(result.size()>20000)throw new IllegalArgumentException("class tree too large"); result.put(p,fileSignature(p));
            }}
            Path root=source.getParent().getParent().getParent();
            result.put(root.resolve("auto-wonder.jar"),fileSignature(root.resolve("auto-wonder.jar")));
            for(String path:System.getProperty("java.class.path","").split(java.io.File.pathSeparator)) {
                Path p=Path.of(path);result.put(p,fileSignature(p));
            }
        } else result.put(source,fileSignature(source));
        return Map.copyOf(result);
    }
    static boolean dependenciesMatch(Path source,Path jar) throws Exception {
        Path root=source.getParent().getParent().getParent();
        List<Path> actual=Arrays.stream(System.getProperty("java.class.path","").split(java.io.File.pathSeparator)).map(Path::of).toList();
        if(actual.isEmpty()||!actual.get(0).equals(source))return false;
        List<Path> expected=new ArrayList<>();expected.add(source);
        try(JarFile archive=new JarFile(jar.toFile())) {
            var idx=archive.getJarEntry("BOOT-INF/classpath.idx");if(idx==null||idx.getSize()>1024*1024)return false;
            String index;try(InputStream in=archive.getInputStream(idx)){index=new String(in.readNBytes(1024*1024+1),java.nio.charset.StandardCharsets.UTF_8);}
            Set<String> seen=new HashSet<>();long total=0;
            for(String line:index.split("\\R")) {
                var match=java.util.regex.Pattern.compile("^- \"BOOT-INF/lib/([A-Za-z0-9_.+-]+\\.jar)\"$").matcher(line);
                if(!match.matches()||!seen.add(match.group(1)))return false;
                String name=match.group(1);var entry=archive.getJarEntry("BOOT-INF/lib/"+name);
                if(entry==null||entry.getSize()<0||entry.getSize()>256L*1024*1024)return false;
                total+=entry.getSize();if(total>512L*1024*1024)return false;
                List<Path> found=new ArrayList<>();
                for(String layer:List.of("dependencies","snapshot-dependencies","application","spring-boot-loader")) {
                    Path p=root.resolve(layer+"/BOOT-INF/lib/"+name);if(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))found.add(p);
                }
                boolean omitted=found.isEmpty()&&(name.startsWith("slf4j-reload4j-")||name.startsWith("aliyun-sls-v0.6-inner"));
                Path file=omitted?root.resolve("disabled-logging-bindings/"+name):(found.size()==1?found.get(0):null);
                if(file==null||Files.isSymbolicLink(file)||!Files.isRegularFile(file)||Files.size(file)!=entry.getSize())return false;
                try(InputStream expectedBytes=archive.getInputStream(entry);InputStream actualBytes=Files.newInputStream(file)) {
                    byte[] a=new byte[65536],b=new byte[65536];int n;
                    while((n=expectedBytes.read(a))>=0) { if(actualBytes.readNBytes(b,0,n)!=n||!Arrays.equals(Arrays.copyOf(a,n),Arrays.copyOf(b,n)))return false; }
                    if(actualBytes.read()!=-1)return false;
                }
                if(!omitted)expected.add(file);
            }
        }
        return expected.equals(actual);
    }

    static boolean explodedMatches(Path source, Path jar) throws Exception {
        if (Files.isSymbolicLink(jar) || !Files.isRegularFile(jar)) return false;
        Set<String> files = new HashSet<>(); int visited=0;
        try (var paths = Files.walk(source)) {
            var it = paths.iterator();
            while (it.hasNext()) {
                Path path = it.next();
                if (++visited>20000 || Files.isSymbolicLink(path)) return false;
                if (Files.isRegularFile(path) && (!files.add(source.relativize(path).toString()) || files.size() > 20000)) return false;
            }
        }
        Set<String> seen = new HashSet<>(); long total = 0;
        try (JarFile archive = new JarFile(jar.toFile())) {
            var entries = archive.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement(); String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith("BOOT-INF/classes/")) continue;
                String relative = name.substring("BOOT-INF/classes/".length());
                if (!files.contains(relative) || !seen.add(relative) || entry.getSize() < 0 || entry.getSize() > 16*1024*1024) return false;
                total += entry.getSize(); if (total > 512L*1024*1024) return false;
                Path actual=source.resolve(relative);if(Files.size(actual)!=entry.getSize())return false;
                try (InputStream in = archive.getInputStream(entry);InputStream current=Files.newInputStream(actual,LinkOption.NOFOLLOW_LINKS)) {
                    if (!Arrays.equals(in.readNBytes((int)entry.getSize()+1), current.readNBytes((int)entry.getSize()+1))) return false;
                }
            }
        }
        return !seen.isEmpty() && seen.equals(files);
    }
}
