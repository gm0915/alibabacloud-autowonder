package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.Test;

class NpmRuntimePlatformBasesTest {
    @Test void sameUnsignedPackagesSupportAllOsThroughTwoPlatformBasesWithoutCustomerConfiguration() throws Exception {
        var json=new ObjectMapper();var registry="https://registry.npmjs.org";
        var responses=new HashMap<URI,byte[]>();
        var reader=new NpmRuntimeReleaseReader("","","",uri->{
            assertTrue(responses.containsKey(uri),uri.toString());return new ByteArrayInputStream(responses.get(uri));
        });
        var releases=new RuntimeReleaseController("","",reader);
        // Exercise the configured default without pinning fixtures to a past recommendation.
        String version=releases.recommendedVersion();
        byte[] inner="fixture-runtime".getBytes(StandardCharsets.UTF_8);
        String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(inner));
        for(String os:List.of("linux","darwin","windows")) for(String arch:List.of("amd64","arm64")) {
            String ext=os.equals("windows")?".exe":"";
            String shortName="autowonder-managed-"+os+"-"+arch,name="@alicloud/"+shortName;
            var components=List.of("autowonder-daemon"+ext,"autowonder-manager"+ext,"dependencies/node"+ext,
                    "dependencies/qodercli"+ext,"dependencies/ca.pem","dependencies/npm/lib/workitem-upload.js",
                    "dependencies/npm/lib/workitem-download.js","dependencies/npm/bin/qoder-bootstrap.js").stream()
                    .map(p->new RuntimeReleaseController.ComponentDigest(p,"b".repeat(64))).toList();
            var manifest=new RuntimeReleaseController.UnsignedManifest(1,version,os,arch,
                    "/api/runtime-artifacts/"+os+"/"+arch+"/"+version,digest,"autowonder-manager"+ext,1,"npm-integrity-v1",components);
            var pkg=json.createObjectNode().put("name",name).put("version",version);pkg.set("autowonderManifest",json.valueToTree(manifest));
            byte[] archive=NpmRuntimeReleaseReaderTest.packFiles(Map.of("package/package.json",json.writeValueAsBytes(pkg),"package/runtime.tar.gz",inner));
            String tarball=registry+"/"+name+"/-/"+shortName+"-"+version+".tgz";
            var metadata=pkg.deepCopy();metadata.putObject("dist").put("tarball",tarball)
                    .put("integrity","sha512-"+Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(archive)));
            responses.put(URI.create(registry+"/@alicloud%2F"+shortName+"/"+version),json.writeValueAsBytes(metadata));
            responses.put(URI.create(tarball),archive);
        }
        var catalog=new RuntimeBootstrapCatalog("","",releases);
        var branding=mock(PlatformBrandingService.class);var instances=mock(RuntimeInstanceService.class);
        var management=mock(RuntimeManagementService.class);var service=new RuntimeBootstrapService(instances,management,catalog,branding);
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        var row=new RuntimeInstanceDO();row.setDisplayName("Runtime");when(management.require(actor,9)).thenReturn(row);
        var credentials=new RuntimeCredentialService();var state=credentials.create();
        String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.authenticate(ticket)).thenReturn(credentials.authenticate(state,ticket));
        for(String os:List.of("linux","darwin","windows")) {
            when(instances.bootstrapIdentity(auth,os)).thenReturn(Map.of("installationId","install","requestId","req"));
            when(instances.bootstrapRegistration(actor,9,"req",os)).thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"install",ticket));
        }
        for(String base:List.of("https://first.example","https://second.example/platform")) {
            when(branding.effectivePublicBaseUrl()).thenReturn(base+"/");
            assertEquals(List.of("macos","linux","windows"),service.capability().supportedOs());
            for(String uiOS:List.of("macos","linux","windows")) {
                String os=RuntimeBootstrapService.nativeOS(uiOS),script=service.script(uiOS);
                for(String arch:List.of("amd64","arm64")) {
                    assertTrue(script.contains(base+"/api/runtime-artifacts/"+os+"/"+arch+"/"+version));
                    var enrollment=service.enrollment(auth,ticket,new RuntimeBootstrapService.EnrollmentRequest(os,arch));
                    assertEquals(base,enrollment.endpoint());assertEquals(new RuntimeBootstrapCatalog.Trust("npm-integrity-v1",""),enrollment.trust());
                    assertNull(enrollment.manifest().signature());assertTrue(enrollment.manifest().artifactURL().startsWith("/api/runtime-artifacts/"));
                    assertEquals(enrollment.manifest(),releases.validateRepairManifest(enrollment.manifest(),version,digest,os,arch));
                    try(var artifact=reader.artifact(version,os,arch)){assertArrayEquals(inner,java.nio.file.Files.readAllBytes(artifact.path()));}
                }
                String command=service.command(actor,9,new RuntimeBootstrapService.Renew("req",uiOS)).command();
                if(os.equals("windows")) {
                    String prefix="powershell -NoProfile -EncodedCommand ";assertTrue(command.startsWith(prefix));
                    command=new String(Base64.getDecoder().decode(command.substring(prefix.length())),StandardCharsets.UTF_16LE);
                }
                String caPrefix=os.equals("windows")?"$env:NODE_USE_SYSTEM_CA='1'; ":"NODE_USE_SYSTEM_CA=1 ";
                assertTrue(command.contains(caPrefix+"npx -y @alicloud/autowonder-managed@"+version+" connect --server-url "));
                assertTrue(command.startsWith(os.equals("windows")?"[Console]::Error.WriteLine(":"printf '%s\\n' "));
                assertTrue(command.contains(base));assertTrue(command.endsWith(" --token '"+ticket+"'"));
                if(!os.equals("windows")) {
                    var process=new ProcessBuilder("bash","-n").start();process.getOutputStream().write(script.getBytes(StandardCharsets.UTF_8));process.getOutputStream().close();
                    assertEquals(0,process.waitFor());
                } else {assertTrue(script.startsWith("param("));assertTrue(script.contains("--ticket-file"));}
            }
        }
    }
}
