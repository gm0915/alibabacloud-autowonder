package com.aliyun.autowonder.runtimeinstance;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
class RuntimeBootstrapCatalogTest {
    @TempDir Path temp;
    @Test void trustedCompleteProfileEmitsRawPinnedKeyAndRejectsMissingOrMismatchedDependencies() throws Exception {
        var keys=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var releases=mock(RuntimeReleaseController.class);
        var components=List.of("daemon","runtime","deps/node","deps/qoder","deps/ca.pem","helpers/workitem-upload.js","helpers/workitem-download.js","bin/qoder-bootstrap.js").stream()
                .map(p->new RuntimeReleaseController.ComponentDigest(p,"b".repeat(64))).toList();
        var manifest=RuntimeReleaseController.sign(new RuntimeReleaseController.UnsignedManifest(1,"v1","darwin","arm64","https://example.test/release.tgz","a".repeat(64),"runtime",1,"key1",components),keys.getPrivate());
        when(releases.recommended("darwin","arm64")).thenReturn(manifest);
        var profile=new RuntimeBootstrapCatalog.Profile("darwin","arm64","v1","daemon",new RuntimeBootstrapCatalog.Dependencies("deps/node","deps/qoder","helpers","deps/ca.pem","qoder"));
        Path catalog=temp.resolve("bootstrap.json"),pub=temp.resolve("pub.pem");
        Files.writeString(catalog,new ObjectMapper().writeValueAsString(List.of(profile)));
        Files.writeString(pub,"-----BEGIN PUBLIC KEY-----\n"+Base64.getEncoder().encodeToString(keys.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----\n");
        var subject=new RuntimeBootstrapCatalog(catalog.toString(),pub.toString(),releases);
        assertEquals(32,Base64.getDecoder().decode(subject.resolve("darwin","arm64").trust().publicKey()).length);
        assertTrue(subject.distributions("linux").isEmpty());
        assertThrows(ManagedCompatibilityGate.Unavailable.class,()->subject.resolve("darwin","amd64"));
        Files.writeString(catalog,new ObjectMapper().writeValueAsString(List.of(new RuntimeBootstrapCatalog.Profile("darwin","arm64","v1","not-signed",profile.dependencies()))));
        assertThrows(IllegalArgumentException.class,()->subject.resolve("darwin","arm64"));
        Files.writeString(catalog,new ObjectMapper().writeValueAsString(List.of(profile)));
        Files.writeString(pub,Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded()));
        assertThrows(IllegalArgumentException.class,()->subject.resolve("darwin","arm64"));
    }
    @Test void rejectsRemotePlainHttpCredentialsAndTraversalButAllowsLocalAcceptance() {
        assertEquals("http://127.0.0.1:7001",RuntimeBootstrapCatalog.secureURL("http://127.0.0.1:7001"));
        for(String url:List.of("http://example.com/release","https://user:pass@example.com/release","file:///tmp/release"))assertThrows(IllegalArgumentException.class,()->RuntimeBootstrapCatalog.secureURL(url));
        for(String path:List.of("../daemon","/bin/daemon","bin//daemon","bin/./daemon","bin/daemon;sh"))assertThrows(IllegalArgumentException.class,()->RuntimeBootstrapCatalog.safePath(path));
    }
}
