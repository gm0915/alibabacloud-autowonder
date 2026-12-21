package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit offline fixtures: none of these outcomes qualify a running release. */
class RuntimeQualificationCatalogTest {
    @TempDir Path root;
    final ObjectMapper json = new ObjectMapper();
    final String artifact = "a".repeat(64);
    Path catalog() { return root.resolve("catalog.json"); }
    Path sidecar() { return root.resolve("catalog.json.qualification.json"); }
    ObjectNode fixture() throws Exception {
        var manifest=json.valueToTree(new RuntimeReleaseController.UnsignedManifest(1,"tested","linux","arm64","https://example.invalid/package","b".repeat(64),"autowonder-manager",1,"local",List.of(new RuntimeReleaseController.ComponentDigest("autowonder-manager","c".repeat(64)),new RuntimeReleaseController.ComponentDigest("autowonder-daemon","d".repeat(64)))));
        Files.write(catalog(),json.writeValueAsBytes(List.of(manifest)));
        var profile=json.createObjectNode();profile.put("os","linux");profile.put("arch","arm64");profile.put("provider","qoder");profile.put("cliVersion","unit-fixture-cli");
        profile.set("migration",json.valueToTree(Map.of("sourceVersion","old","rollbackVersion","compat-c","rootLayout","original-v1","proxyScope","dedicated")));
        String id=RuntimeQualificationCatalog.sha(RuntimeQualificationCatalog.canonical(profile)).substring(0,24);profile.put("id",id);
        var value=json.createObjectNode();value.put("schema","managed-qualification/v1");value.put("catalogSha256",RuntimeQualificationCatalog.sha(Files.readAllBytes(catalog())));value.put("platformArtifactSha256",artifact);
        for(String field:List.of("platformSourceSnapshot","runtimeSourceSnapshot","selectionSha256"))value.put(field,"e".repeat(64));
        for(String field:List.of("platformSourceSha","runtimeSourceSha"))value.put(field,"e".repeat(40));
        value.putArray("profiles").add(profile);
        var entry=value.putArray("entries").addObject();entry.put("profileId",id);entry.put("releaseKey","tested");entry.put("digest","b".repeat(64));entry.put("workerSha256","d".repeat(64));entry.put("manifestSha256",RuntimeQualificationCatalog.sha(RuntimeQualificationCatalog.canonical(manifest)));entry.putArray("reportSha256").add("f".repeat(64));
        var groups=entry.putObject("groups");RuntimeQualificationCatalog.GROUPS.forEach(g->groups.put(g,"PASS"));
        Files.write(sidecar(),json.writeValueAsBytes(value));return value;
    }
    @Test void exactCandidateIndependentOutcomesAndActualArtifactBound() throws Exception {
        var report=fixture();var actual=new AtomicReference<>(Optional.of(artifact));var reader=new RuntimeQualificationCatalog(catalog().toString(),actual::get);
        assertEquals(Set.copyOf(RuntimeQualificationCatalog.GROUPS),reader.qualifiedGroups(null));
        ((ObjectNode)report.at("/entries/0/groups")).put("explicitMigrationProfile","NOT_RUN");Files.write(sidecar(),json.writeValueAsBytes(report));
        assertEquals(Set.of("defaultLocalLifecycle","defaultNeutralPath"),reader.qualifiedGroups(null));
        actual.set(Optional.of("0".repeat(64)));assertTrue(reader.qualifiedGroups(null).isEmpty(),"cached report must not authorize a different actual running candidate");
        actual.set(Optional.empty());assertTrue(reader.qualifiedGroups(null).isEmpty());
    }
    @Test void detailUsesObservedAndDesiredNeverRecommendationOrHeartbeatLayoutClaim() throws Exception {
        fixture();var reader=new RuntimeQualificationCatalog(catalog().toString(),()->Optional.of(artifact));var instance=new RuntimeInstanceDO();
        instance.setBootstrapManifest("{\"os\":\"linux\",\"arch\":\"arm64\"}");instance.setDesiredRelease("tested");
        assertTrue(reader.qualifiedGroups(instance).isEmpty());instance.setObservedRelease("different");assertTrue(reader.qualifiedGroups(instance).isEmpty());
        instance.setObservedRelease("tested");instance.setResourceSummary("{\"profileId\":\"invented\",\"qualified\":true}");
        assertEquals(Set.of("defaultLocalLifecycle","defaultNeutralPath"),reader.qualifiedGroups(instance));
        instance.setDesiredRelease("not-tested");assertTrue(reader.qualifiedGroups(instance).isEmpty());
        instance.setDesiredRelease("tested");instance.setBootstrapManifest("{}");assertTrue(reader.qualifiedGroups(instance).isEmpty());
    }
    @Test void missingMalformedOversizedDuplicateChangedCatalogWorkerAndProfileStayDisabled() throws Exception {
        var reader=new RuntimeQualificationCatalog(catalog().toString(),()->Optional.of(artifact));assertTrue(reader.qualifiedGroups(null).isEmpty());
        for(String field:List.of("catalogSha256","platformArtifactSha256","runtimeSourceSnapshot")) {
            var report=fixture();report.put(field,"invalid");Files.write(sidecar(),json.writeValueAsBytes(report));assertTrue(reader.qualifiedGroups(null).isEmpty(),field);
        }
        var report=fixture();((ObjectNode)report.at("/entries/0")).put("workerSha256","0".repeat(64));Files.write(sidecar(),json.writeValueAsBytes(report));assertTrue(reader.qualifiedGroups(null).isEmpty());
        report=fixture();((com.fasterxml.jackson.databind.node.ArrayNode)report.get("entries")).add(report.at("/entries/0").deepCopy());Files.write(sidecar(),json.writeValueAsBytes(report));assertTrue(reader.qualifiedGroups(null).isEmpty());
        report=fixture();((ObjectNode)report.at("/profiles/0")).put("cliVersion","changed");Files.write(sidecar(),json.writeValueAsBytes(report));assertTrue(reader.qualifiedGroups(null).isEmpty());
        Files.writeString(sidecar(),"[".repeat(5000)+"null"+"]".repeat(5000));assertTrue(reader.qualifiedGroups(null).isEmpty());
        Files.writeString(sidecar(),"{");assertTrue(reader.qualifiedGroups(null).isEmpty());Files.write(sidecar(),new byte[1024*1024+1]);assertTrue(reader.qualifiedGroups(null).isEmpty());
        fixture();Files.writeString(catalog(),"[]");assertTrue(reader.qualifiedGroups(null).isEmpty());
    }
    @Test void auxiliaryCatalogPackagesDoNotAcquireFreshInstallationQualification() throws Exception {
        var report=fixture();var manifests=(com.fasterxml.jackson.databind.node.ArrayNode)json.readTree(catalog().toFile());var auxiliary=manifests.get(0).deepCopy();((ObjectNode)auxiliary).put("releaseKey","upgrade-only");manifests.add(auxiliary);
        Files.write(catalog(),json.writeValueAsBytes(manifests));report.put("catalogSha256",RuntimeQualificationCatalog.sha(Files.readAllBytes(catalog())));Files.write(sidecar(),json.writeValueAsBytes(report));
        assertEquals(Set.copyOf(RuntimeQualificationCatalog.GROUPS),new RuntimeQualificationCatalog(catalog().toString(),()->Optional.of(artifact)).qualifiedGroups(null));
    }
    @Test void explodedArtifactRequiresExactCurrentClassFileSetAndBytes() throws Exception {
        var classes=root.resolve("application/BOOT-INF/classes");Files.createDirectories(classes);Files.writeString(classes.resolve("Actual.class"),"current-code");var jar=root.resolve("auto-wonder.jar");
        try(var output=new JarOutputStream(Files.newOutputStream(jar))){output.putNextEntry(new JarEntry("BOOT-INF/classes/Actual.class"));output.write("current-code".getBytes());output.closeEntry();}
        assertTrue(RuntimeQualificationCatalog.explodedMatches(classes,jar));Files.writeString(classes.resolve("Actual.class"),"changed-code");assertFalse(RuntimeQualificationCatalog.explodedMatches(classes,jar));
        Files.writeString(classes.resolve("Actual.class"),"current-code");Files.writeString(classes.resolve("extra.class"),"extra");assertFalse(RuntimeQualificationCatalog.explodedMatches(classes,jar));
        assertTrue(RuntimeQualificationCatalog.runningArtifact().isEmpty(),"ordinary test/exploded classes have no trusted build binding");
    }
    @Test void actualDependencyOrderAndBytesMustMatchRetainedJar() throws Exception {
        Path classes=root.resolve("application/BOOT-INF/classes"),lib=root.resolve("dependencies/BOOT-INF/lib/example.jar");Files.createDirectories(classes);Files.createDirectories(lib.getParent());Files.writeString(lib,"actual-dependency");Path jar=root.resolve("auto-wonder.jar");
        try(var output=new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry("BOOT-INF/classpath.idx"));output.write("- \"BOOT-INF/lib/example.jar\"\n".getBytes());output.closeEntry();
            output.putNextEntry(new JarEntry("BOOT-INF/lib/example.jar"));output.write("actual-dependency".getBytes());output.closeEntry();
        }
        String original=System.getProperty("java.class.path");
        try {
            System.setProperty("java.class.path",classes+java.io.File.pathSeparator+lib);
            assertTrue(RuntimeQualificationCatalog.dependenciesMatch(classes,jar));
            Files.writeString(lib,"changed-dependency");assertFalse(RuntimeQualificationCatalog.dependenciesMatch(classes,jar));
            Files.writeString(lib,"actual-dependency");System.setProperty("java.class.path",classes+java.io.File.pathSeparator+lib+java.io.File.pathSeparator+lib);
            assertFalse(RuntimeQualificationCatalog.dependenciesMatch(classes,jar));
        } finally {System.setProperty("java.class.path",original);}
    }
}
