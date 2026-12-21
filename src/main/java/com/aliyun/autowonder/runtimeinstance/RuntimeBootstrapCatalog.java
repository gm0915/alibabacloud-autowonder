package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.file.*;
import java.net.URI;
import java.security.*;
import java.util.*;

/** Server-owned distribution configuration; never populated from a client's install request. */
@Component
public class RuntimeBootstrapCatalog {
    public record Dependencies(String nodePath, String qoderPath, String helperRoot, String caPath, String qoderProvider) {}
    public record Profile(String os, String arch, String releaseKey, String daemonPath, Dependencies dependencies) {}
    public record Trust(String keyId, String publicKey) {}
    public record Distribution(Profile profile, RuntimeReleaseController.SignedManifest manifest, Trust trust) {}
    private final String catalogFile, publicKeyFile;
    private final RuntimeReleaseController releases;
    private final ObjectMapper json = new ObjectMapper();

    public RuntimeBootstrapCatalog(@Value("${autowonder.runtime.managed-bootstrap-catalog:}") String catalogFile,
            @Value("${autowonder.runtime.managed-signing-public-key-file:}") String publicKeyFile,
            RuntimeReleaseController releases) {
        this.catalogFile=catalogFile; this.publicKeyFile=publicKeyFile; this.releases=releases;
    }
    boolean usesNpmRegistry() { return releases.usesNpmRegistry(); }
    String recommendedVersion() { return releases.recommendedVersion(); }
    public List<Distribution> distributions(String os) {
        if (!Set.of("linux","darwin","windows").contains(os)) throw new IllegalArgumentException("unsupported operating system");
        if (catalogFile.isBlank() && !usesNpmRegistry()) return List.of();
        try {
            Profile[] profiles;
            if (catalogFile.isBlank()) {
                profiles = new Profile[]{standardProfile(os, "amd64"), standardProfile(os, "arm64")};
            } else {
                if (Files.size(Path.of(catalogFile)) > 1024*1024)
                    throw new IllegalArgumentException("bootstrap configuration exceeds bound");
                profiles=json.readValue(Files.readString(Path.of(catalogFile)), Profile[].class);
            }
            if (profiles.length>32) throw new IllegalArgumentException("too many bootstrap profiles");
            var result=new ArrayList<Distribution>(); var seen=new HashSet<String>();
            for (var p:profiles) {
                if (!os.equals(p.os())) continue;
                if (!Set.of("amd64","arm64").contains(p.arch()) || !seen.add(p.arch())) throw new IllegalArgumentException("invalid bootstrap architecture");
                var m=releases.recommended(p.os(),p.arch());
                if (!m.artifactURL().startsWith("/")) secureURL(m.artifactURL());
                var d=p.dependencies();
                if (catalogFile.isBlank() && os.equals("windows") && m.components().stream().noneMatch(c->c.path().equals("dependencies/qodercli.exe"))) {
                    d=new Dependencies(d.nodePath(),"dependencies/qodercli.cmd",d.helperRoot(),d.caPath(),d.qoderProvider());
                    p=new Profile(p.os(),p.arch(),p.releaseKey(),p.daemonPath(),d);
                }
                if (d==null || d.qoderProvider()==null || !Set.of("qoder","qodercn").contains(d.qoderProvider())) throw new IllegalArgumentException("bootstrap dependencies missing");
                var paths=new HashSet<String>(); m.components().forEach(c->paths.add(c.path()));
                for (String path:List.of(p.daemonPath(),d.nodePath(),d.qoderPath(),d.caPath())) {
                    safePath(path); if (!paths.contains(path)) throw new IllegalArgumentException("bootstrap dependency is not signed");
                }
                safePath(d.helperRoot());
                String helperParent=d.helperRoot().contains("/")?d.helperRoot().substring(0,d.helperRoot().lastIndexOf('/')+1):"";
                for(String helper:List.of(d.helperRoot()+"/workitem-upload.js",d.helperRoot()+"/workitem-download.js",helperParent+"bin/qoder-bootstrap.js"))
                    if(!paths.contains(helper))throw new IllegalArgumentException("bootstrap helpers missing");
                var unsigned=new RuntimeReleaseController.UnsignedManifest(m.schema(),m.releaseKey(),m.os(),m.arch(),m.artifactURL(),m.digest(),m.entrypoint(),m.bootstrapABI(),m.keyId(),m.components());
                RuntimeReleaseController.validate(unsigned);
                if (!os.equals(m.os()) || !p.arch().equals(m.arch())) throw new IllegalArgumentException("bootstrap manifest target mismatch");
                Trust trust;
                if (NpmRuntimeReleaseReader.REGISTRY_KEY_ID.equals(m.keyId())) {
                    if (!usesNpmRegistry() || m.signature()!=null) throw new IllegalArgumentException("invalid registry bootstrap trust");
                    trust=new Trust(m.keyId(),"");
                } else {
                    var key=ManagedReleaseTrust.load(publicKeyFile);
                    var verifier=Signature.getInstance("Ed25519"); verifier.initVerify(key); verifier.update(RuntimeReleaseController.signingBytes(unsigned));
                    if (m.signature()==null || !verifier.verify(Base64.getDecoder().decode(m.signature()))) throw new IllegalArgumentException("bootstrap signing key mismatch");
                    byte[] der=key.getEncoded();
                    trust=new Trust(m.keyId(),Base64.getEncoder().encodeToString(Arrays.copyOfRange(der, der.length-32, der.length)));
                }
                result.add(new Distribution(p,m,trust));
            }
            return List.copyOf(result);
        } catch (RuntimeException e) { throw e; }
        catch (Exception e) { throw new ManagedCompatibilityGate.Unavailable("bootstrap distribution unavailable"); }
    }
    public Distribution resolve(String os,String arch) {
        return distributions(os).stream().filter(d->d.profile().arch().equals(arch)).findFirst()
                .orElseThrow(()->new ManagedCompatibilityGate.Unavailable("bootstrap architecture unavailable"));
    }
    private static Profile standardProfile(String os, String arch) {
        String ext=os.equals("windows")?".exe":"";
        return new Profile(os,arch,null,"autowonder-daemon"+ext,
                new Dependencies("dependencies/node"+ext,"dependencies/qodercli"+ext,
                        "dependencies/npm/lib","dependencies/ca.pem","qoder"));
    }
    static void safePath(String path) {
        if (path==null || !path.matches("[A-Za-z0-9._/-]{1,512}") || path.startsWith("/") || Arrays.stream(path.split("/",-1)).anyMatch(s->s.isEmpty() || s.equals(".") || s.equals("..")))
            throw new IllegalArgumentException("unsafe bootstrap component path");
    }
    static String secureURL(String value) {
        URI uri=URI.create(value);
        boolean loopback=Set.of("localhost","127.0.0.1","[::1]","::1").contains(Objects.toString(uri.getHost(),""));
        if (uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())&&loopback)))
            throw new IllegalArgumentException("bootstrap URL must use HTTPS");
        return value;
    }
}
