package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NpmRuntimeBootstrapCatalogTest {
    @TempDir Path temp;

    @Test void registryDefaultsCoverStandardLayoutsAndRejectUnsignedDependencies() throws Exception {
        var fixture = new NpmRuntimeReleaseReaderTest();fixture.temp=temp;fixture.fixture();
        var releases = org.mockito.Mockito.mock(RuntimeReleaseController.class);
        org.mockito.Mockito.when(releases.usesNpmRegistry()).thenReturn(true);
        org.mockito.Mockito.when(releases.recommendedVersion()).thenReturn("0.4.0");
        for (String os : List.of("linux", "darwin", "windows")) {
            for (String arch : List.of("amd64", "arm64")) {
                String ext=os.equals("windows")?".exe":"";
                var paths=List.of("autowonder-daemon"+ext,"autowonder-manager"+ext,"dependencies/node"+ext,
                        "dependencies/qodercli"+ext,"dependencies/ca.pem","dependencies/npm/lib/workitem-upload.js",
                        "dependencies/npm/lib/workitem-download.js","dependencies/npm/bin/qoder-bootstrap.js");
                var components=paths.stream().map(p->new RuntimeReleaseController.ComponentDigest(p,"b".repeat(64))).toList();
                var manifest=new RuntimeReleaseController.SignedManifest(1,"0.4.0",os,arch,
                        "/api/runtime-artifacts/"+os+"/"+arch+"/0.4.0","a".repeat(64),"autowonder-manager"+ext,1,"npm-integrity-v1",components,null);
                org.mockito.Mockito.when(releases.recommended(os,arch)).thenReturn(manifest);
            }
            var catalog=new RuntimeBootstrapCatalog("","",releases);
            assertEquals(2,catalog.distributions(os).size());
            var profile=catalog.resolve(os,"arm64").profile();
            assertEquals("dependencies/npm/lib",profile.dependencies().helperRoot());
            assertEquals("dependencies/ca.pem",profile.dependencies().caPath());
            assertEquals("qoder",profile.dependencies().qoderProvider());
            assertEquals(new RuntimeBootstrapCatalog.Trust("npm-integrity-v1",""),catalog.resolve(os,"arm64").trust());
        }
        var catalog=new RuntimeBootstrapCatalog("","",releases);
        var original=releases.recommended("windows","arm64");
        var cmdComponents=original.components().stream().map(c->c.path().equals("dependencies/qodercli.exe")
                ? new RuntimeReleaseController.ComponentDigest("dependencies/qodercli.cmd",c.digest()):c).toList();
        var cmd=new RuntimeReleaseController.SignedManifest(1,"0.4.0","windows","arm64",
                original.artifactURL(),original.digest(),original.entrypoint(),1,"npm-integrity-v1",cmdComponents,null);
        org.mockito.Mockito.when(releases.recommended("windows","arm64")).thenReturn(cmd);
        assertEquals("dependencies/qodercli.cmd",catalog.resolve("windows","arm64").profile().dependencies().qoderPath());
        var missing=cmdComponents.stream().filter(c->!c.path().equals("dependencies/ca.pem")).toList();
        org.mockito.Mockito.when(releases.recommended("windows","arm64")).thenReturn(
                new RuntimeReleaseController.SignedManifest(1,"0.4.0","windows","arm64",cmd.artifactURL(),cmd.digest(),cmd.entrypoint(),1,"npm-integrity-v1",missing,null));
        assertThrows(IllegalArgumentException.class,()->catalog.resolve("windows","arm64"));
        org.mockito.Mockito.when(releases.usesNpmRegistry()).thenReturn(false);
        assertTrue(catalog.distributions("windows").isEmpty());
    }

    @Test void staticFirstInstallProfileResolvesSignedNpmReleaseWithoutPerReleaseCatalogOrPrivateKey() throws Exception {
        var fixture = new NpmRuntimeReleaseReaderTest();
        fixture.temp = temp;
        fixture.fixture();
        var components = List.of("daemon", "runtime", "deps/node", "deps/qoder", "deps/ca.pem",
                "helpers/workitem-upload.js", "helpers/workitem-download.js", "bin/qoder-bootstrap.js").stream()
                .map(path -> new RuntimeReleaseController.ComponentDigest(path, "b".repeat(64))).toList();
        var manifest = RuntimeReleaseController.sign(new RuntimeReleaseController.UnsignedManifest(1, fixture.version,
                "linux", "arm64", fixture.manifest.artifactURL(), fixture.manifest.digest(), "runtime", 1,
                fixture.manifest.keyId(), components), fixture.keys.getPrivate());
        fixture.metadata.set("autowonderManifest", fixture.json.valueToTree(manifest));
        fixture.publishMetadata();
        var profile = new RuntimeBootstrapCatalog.Profile("linux", "arm64", null, "daemon",
                new RuntimeBootstrapCatalog.Dependencies("deps/node", "deps/qoder", "helpers", "deps/ca.pem", "qoder"));
        var profiles = temp.resolve("bootstrap-profiles.json");
        Files.write(profiles, fixture.json.writeValueAsBytes(List.of(profile)));
        var releases = new RuntimeReleaseController("", "", fixture.reader);
        org.springframework.test.util.ReflectionTestUtils.setField(releases, "managedRecommendedVersion", fixture.version);
        var catalog = new RuntimeBootstrapCatalog(profiles.toString(), fixture.publicKey.toString(), releases);
        var distribution = catalog.resolve("linux", "arm64");
        assertEquals(manifest, distribution.manifest());
        assertEquals(32, Base64.getDecoder().decode(distribution.trust().publicKey()).length);
        assertEquals(profile.dependencies(), distribution.profile().dependencies());
        assertEquals(List.of(fixture.metadataURL()), fixture.requested);
    }
}
