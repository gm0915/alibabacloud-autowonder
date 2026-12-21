package com.aliyun.autowonder.runtimeinstance;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import java.nio.charset.StandardCharsets;
import java.util.*;
class RuntimeBootstrapServiceTest {
    final RuntimeInstanceService instances=mock(RuntimeInstanceService.class);
    final RuntimeManagementService management=mock(RuntimeManagementService.class);
    final RuntimeBootstrapCatalog catalog=mock(RuntimeBootstrapCatalog.class);
    final RuntimeCredentialService credentials=new RuntimeCredentialService();
    final PlatformBrandingService branding=mock(PlatformBrandingService.class);
    final RuntimeBootstrapService service=new RuntimeBootstrapService(instances,management,catalog,branding);
    RuntimeBootstrapCatalog.Distribution distribution(String os){
        return new RuntimeBootstrapCatalog.Distribution(new RuntimeBootstrapCatalog.Profile(os,"arm64","v1","bin/daemon",new RuntimeBootstrapCatalog.Dependencies("deps/node","deps/qoder","helpers","deps/ca","qoder")),
                new RuntimeReleaseController.SignedManifest(1,"v1",os,"arm64","https://cdn.example.test/release.tgz","a".repeat(64),"runtime",1,"key",List.of(),"signed"),new RuntimeBootstrapCatalog.Trust("key","public"));
    }
    @Test void terminalProgressUsesEnglishLocaleAndKeepsDownloadVerification() {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.distributions("darwin")).thenReturn(List.of(distribution("darwin")));
        when(catalog.distributions("windows")).thenReturn(List.of(distribution("windows")));
        var previous=org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.US);
            for(String os:List.of("macos","windows")) {
                String script=service.script(os);
                assertTrue(script.contains("Downloading the runtime launcher."));
                assertTrue(script.contains("Verifying and extracting the runtime launcher."));
                assertTrue(script.contains("Starting the runtime installer."));
                assertFalse(script.contains("正在"));
                assertTrue(script.contains("a".repeat(64)));
                assertFalse(script.contains("awrt1."));
            }
            assertTrue(service.script("macos").contains("curl --fail --progress-bar --show-error"));
        } finally { org.springframework.context.i18n.LocaleContextHolder.setLocaleContext(previous); }
    }
    @Test void scriptUsesNativeBootstrapAndPinnedDigestWithoutNodePrerequisiteOrCredential() throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        for(String os:List.of("linux","darwin","windows"))when(catalog.distributions(os)).thenReturn(List.of(distribution(os)));
        assertEquals(List.of("macos","linux","windows"),service.capability().supportedOs());
        for(String os:List.of("macos","linux","windows")) {
            String script=service.script(os);
            assertTrue(script.contains("--ticket-stdin"));assertTrue(script.contains("a".repeat(64)));
            assertTrue(script.contains("https://platform.example.test/api/runtime-control/v1/enrollment"));
            if(os.equals("windows")){
                assertTrue(script.contains("-Verb RunAs"));assertTrue(script.contains("--ticket-file"));
                assertFalse(script.contains("-ArgumentList $Ticket"));
                java.nio.file.Files.writeString(java.nio.file.Path.of("target/runtime-bootstrap-windows.ps1"),script);
            }
            assertFalse(script.contains("npx"));assertFalse(script.contains("npm install"));assertFalse(script.contains("awrt1."));
            if(!os.equals("windows")){
                var process=new ProcessBuilder("bash","-n").start();
                process.getOutputStream().write(script.getBytes(java.nio.charset.StandardCharsets.UTF_8));process.getOutputStream().close();
                assertEquals(0,process.waitFor());
            }
        }
    }
    @Test void unixScriptSmallDemoVerifiesArchiveAndPassesTicketOnlyOnStdin(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var bin=java.nio.file.Files.createDirectory(temp.resolve("bin"));
        var contents=java.nio.file.Files.createDirectory(temp.resolve("contents"));
        java.nio.file.Files.createDirectory(contents.resolve("bin"));
        java.nio.file.Files.writeString(contents.resolve("bin/daemon"),"#!/bin/bash\nset -eu\nIFS= read -r ticket\n[ \"$ticket\" = fixture-ticket ]\n[ \"$1 $2\" = 'runtime enroll' ]\nprintf enrolled\n");
        var archive=temp.resolve("release.tgz");
        assertEquals(0,new ProcessBuilder("tar","-czf",archive.toString(),"-C",contents.toString(),"bin/daemon").start().waitFor());
        String digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(archive)));
        java.nio.file.Files.writeString(bin.resolve("curl"),"#!/bin/bash\nwhile [ $# -gt 0 ]; do if [ \"$1\" = --output ]; then cp \"$DEMO_ARCHIVE\" \"$2\"; exit 0; fi; shift; done\nexit 1\n");
        java.nio.file.Files.writeString(bin.resolve("uname"),"#!/bin/bash\nprintf arm64\n");
        java.nio.file.Files.writeString(bin.resolve("mktemp"),"#!/bin/bash\ncase \"$2\" in \"$HOME\"/.autowonder-bootstrap.*) exec /usr/bin/mktemp \"$@\";; *) echo 'system scratch is unavailable' >&2; exit 126;; esac\n");
        assertTrue(bin.resolve("mktemp").toFile().setExecutable(true));
        assertTrue(bin.resolve("curl").toFile().setExecutable(true));assertTrue(bin.resolve("uname").toFile().setExecutable(true));
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        var d=distribution("darwin");var m=d.manifest();
        var actual=new RuntimeBootstrapCatalog.Distribution(d.profile(),new RuntimeReleaseController.SignedManifest(m.schema(),m.releaseKey(),m.os(),m.arch(),m.artifactURL(),digest,m.entrypoint(),m.bootstrapABI(),m.keyId(),m.components(),m.signature()),d.trust());
        when(catalog.distributions("darwin")).thenReturn(List.of(actual));
        var builder=new ProcessBuilder("/bin/bash","-c",service.script("macos")).redirectErrorStream(true);
        builder.environment().put("LC_ALL","C");builder.environment().put("LANG","C");
        builder.environment().put("HOME",java.nio.file.Files.createDirectory(temp.resolve("home")).toString());
        // System temporary storage can be unavailable or mounted noexec; bootstrap must use its own HOME scratch.
        builder.environment().put("TMPDIR",temp.resolve("unavailable-system-temp").toString());
        builder.environment().put("PATH",bin+":/usr/bin:/bin");builder.environment().put("DEMO_ARCHIVE",archive.toString());
        var process=builder.start();process.getOutputStream().write("fixture-ticket\n".getBytes());process.getOutputStream().close();
        assertTrue(process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS));
        String output=new String(process.getInputStream().readAllBytes());
        assertEquals(0,process.exitValue(),output);assertTrue(output.endsWith("enrolled"),output);
        assertTrue(output.contains("正在下载运行时启动程序"),output);
        assertTrue(output.contains("正在校验并解压运行时启动程序"),output);
        assertTrue(output.contains("正在启动运行时安装程序"),output);
        assertFalse(output.contains("fixture-ticket"));
        // Wrong digest fails before invoking even this harmless launcher.
        when(catalog.distributions("darwin")).thenReturn(List.of(d));
        var rejectedBuilder=new ProcessBuilder("/bin/bash","-c",service.script("macos")).redirectErrorStream(true);
        rejectedBuilder.environment().putAll(builder.environment());var rejected=rejectedBuilder.start();
        rejected.getOutputStream().write("fixture-ticket\n".getBytes());rejected.getOutputStream().close();
        assertTrue(rejected.waitFor(10,java.util.concurrent.TimeUnit.SECONDS));assertEquals(65,rejected.exitValue());
        assertFalse(new String(rejected.getInputStream().readAllBytes()).contains("enrolled"));
    }

    private Map<String,Object> localPackage(String release, String os) throws Exception {
        return localPackage(release, os, true);
    }
    private Map<String,Object> localPackage(String release, String os, boolean legacyProxy) throws Exception {
        var keys=java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String ext=os.equals("windows")?".exe":"";
        var dependencies=new RuntimeBootstrapCatalog.Dependencies("dependencies/node"+ext,"dependencies/qodercli"+ext,"dependencies/npm/lib","dependencies/ca.pem","qoder");
        var paths=new ArrayList<>(List.of("autowonder-manager"+ext,"autowonder-shell"+ext,"autowonder-daemon"+ext,dependencies.nodePath(),dependencies.qoderPath(),dependencies.caPath(),dependencies.helperRoot()+"/workitem-upload.js",dependencies.helperRoot()+"/workitem-download.js","dependencies/npm/bin/qoder-bootstrap.js"));
        if(legacyProxy)paths.add("token-proxy.js");
        var unsigned=new RuntimeReleaseController.UnsignedManifest(1,release,os,"arm64","/api/runtime-artifacts/"+os+"/arm64/"+release,"a".repeat(64),"autowonder-manager"+ext,1,"local-install-v1",paths.stream().map(path->new RuntimeReleaseController.ComponentDigest(path,"b".repeat(64))).toList());
        var manifest=RuntimeReleaseController.sign(unsigned,keys.getPrivate());
        byte[] encoded=keys.getPublic().getEncoded();
        var trust=new RuntimeBootstrapCatalog.Trust("local-install-v1",Base64.getEncoder().encodeToString(Arrays.copyOfRange(encoded,encoded.length-32,encoded.length)));
        return new LinkedHashMap<>(Map.of("manifest",manifest,"trust",trust,"dependencies",dependencies));
    }
    private RuntimeBootstrapService.EnrollmentRequest localRequest(String os,Map<String,Object> local) throws Exception {
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        return assertDoesNotThrow(()->json.readValue(json.writeValueAsBytes(Map.of("os",os,"arch","arm64","localPackage",local)),RuntimeBootstrapService.EnrollmentRequest.class));
    }
    @Test void localPackageEnrollmentAcceptsNativeCreditsPackageWithoutProxy() throws Exception {
        assertLocalProxyCompatibility(false);
    }
    @Test void localPackageEnrollmentAcceptsHistoricalPackageWithProxy() throws Exception {
        assertLocalProxyCompatibility(true);
    }
    private void assertLocalProxyCompatibility(boolean legacyProxy) throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        for(String os:List.of("linux","darwin","windows")) {
            when(instances.bootstrapIdentity(auth,os)).thenReturn(Map.of("installationId","installation","requestId","request"));
            var local=localPackage("0.4.8",os,legacyProxy);
            var response=service.enrollment(auth,"short-ticket",localRequest(os,local));
            assertEquals(local.get("manifest"),response.manifest());
            assertEquals(legacyProxy,response.manifest().components().stream().anyMatch(c->c.path().equals("token-proxy.js")));
            assertEquals(1,response.manifest().schema());
            verify(instances).freezeEnrollmentManifest(auth,response.manifest());
        }
        verifyNoInteractions(catalog);
    }
    @Test void localPackageEnrollmentKeepsSelectedVersionWithoutConsultingRecommendation() throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.bootstrapIdentity(auth,"linux")).thenReturn(Map.of("installationId","installation","requestId","request"));
        for(String release:List.of("0.4.3-beta.0","0.4.1","0.4.8")) {
            var local=localPackage(release,"linux");
            var response=service.enrollment(auth,"short-ticket",localRequest("linux",local));
            assertEquals(release,response.manifest().releaseKey());
            assertEquals(local.get("manifest"),response.manifest());
            assertEquals(local.get("trust"),response.trust());
            assertEquals(local.get("dependencies"),response.dependencies());
            verify(instances).freezeEnrollmentManifest(auth,response.manifest());
        }
        verifyNoInteractions(catalog);
    }
    @Test void localPackageEnrollmentRejectsChangedSignatureAndOperatingSystem() throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.bootstrapIdentity(auth,"linux")).thenReturn(Map.of("installationId","installation","requestId","request"));
        var local=localPackage("0.4.3-beta.0","linux");
        var m=(RuntimeReleaseController.SignedManifest)local.get("manifest");
        local.put("manifest",new RuntimeReleaseController.SignedManifest(m.schema(),m.releaseKey(),m.os(),m.arch(),m.artifactURL(),m.digest(),m.entrypoint(),m.bootstrapABI(),m.keyId(),m.components(),Base64.getEncoder().encodeToString(new byte[64])));
        var altered=localRequest("linux",local);
        assertThrows(IllegalArgumentException.class,()->service.enrollment(auth,"short-ticket",altered));
        var wrongOs=localRequest("linux",localPackage("0.4.3-beta.0","darwin"));
        assertThrows(IllegalArgumentException.class,()->service.enrollment(auth,"short-ticket",wrongOs));
        verify(instances,never()).freezeEnrollmentManifest(any(),any());
        verifyNoInteractions(catalog);
    }
    @Test void localPackageEnrollmentRejectsUnpinnedDependencies() throws Exception {
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.bootstrapIdentity(auth,"linux")).thenReturn(Map.of("installationId","installation","requestId","request"));
        var local=localPackage("0.4.3-beta.0","linux");
        local.put("dependencies",new RuntimeBootstrapCatalog.Dependencies("dependencies/unlisted-node","dependencies/qodercli","dependencies/npm/lib","dependencies/ca.pem","qoder"));
        var request=localRequest("linux",local);
        assertThrows(IllegalArgumentException.class,()->service.enrollment(auth,"short-ticket",request));
        verify(instances,never()).freezeEnrollmentManifest(any(),any());
    }
    @Test void localPackageEnrollmentRejectsMissingDependencyPathsAsInvalidInput() throws Exception {
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.bootstrapIdentity(auth,"linux")).thenReturn(Map.of("installationId","installation","requestId","request"));
        for(int missing=0;missing<3;missing++) {
            var local=localPackage("0.4.3-beta.0","linux");
            var paths=new String[]{"dependencies/node","dependencies/qodercli","dependencies/ca.pem"};paths[missing]=null;
            local.put("dependencies",new RuntimeBootstrapCatalog.Dependencies(paths[0],paths[1],"dependencies/npm/lib",paths[2],"qoder"));
            var request=localRequest("linux",local);
            assertThrows(IllegalArgumentException.class,()->service.enrollment(auth,"short-ticket",request));
        }
        verify(instances,never()).freezeEnrollmentManifest(any(),any());
    }
    @Test void localPackageEnrollmentStillRequiresScopedRegistrationIdentity() throws Exception {
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.bootstrapIdentity(auth,"linux")).thenThrow(new SecurityException("runtime scope denied"));
        var request=localRequest("linux",localPackage("0.4.3-beta.0","linux"));
        assertThrows(SecurityException.class,()->service.enrollment(auth,"short-ticket",request));
        verify(instances,never()).freezeEnrollmentManifest(any(),any());
        verifyNoInteractions(catalog);
    }
    @Test void enrollmentUsesAuthenticatedIdentityAndServerOriginAndFreezesTarget() {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test/");
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        var d=distribution("darwin");when(catalog.resolve("darwin","arm64")).thenReturn(d);
        when(instances.bootstrapIdentity(auth,"darwin")).thenReturn(Map.of("installationId","installation","requestId","request"));
        var response=service.enrollment(auth,"short-ticket",new RuntimeBootstrapService.EnrollmentRequest("darwin","arm64"));
        assertEquals("managed-enrollment/v1",response.schema());assertEquals("https://platform.example.test",response.endpoint());
        assertEquals("installation",response.installationId());assertEquals(d.profile().dependencies(),response.dependencies());
        assertFalse(response.toString().contains("short-ticket"));verify(instances).freezeEnrollmentManifest(auth,d.manifest());
    }
    @Test void windowsCopyCommandRunsFromCmdOrPowerShellAndUsesOnlyShortTicket() {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.distributions("windows")).thenReturn(List.of(distribution("windows")));
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);var row=new RuntimeInstanceDO();row.setDisplayName("Windows runtime");when(management.require(actor,9)).thenReturn(row);
        var state=credentials.create();String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.authenticate(ticket)).thenReturn(credentials.authenticate(state,ticket));
        when(instances.bootstrapRegistration(actor,9,"req","windows")).thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"installation",ticket));
        var command=service.command(actor,9,new RuntimeBootstrapService.Renew("req","windows"));
        String prefix="powershell -NoProfile -EncodedCommand ";assertTrue(command.command().startsWith(prefix));
        String decoded=new String(Base64.getDecoder().decode(command.command().substring(prefix.length())),java.nio.charset.StandardCharsets.UTF_16LE);
        assertTrue(decoded.startsWith("$ProgressPreference='SilentlyContinue'; $ErrorActionPreference='Stop'; "));
        assertTrue(service.script("windows").contains("$ProgressPreference='SilentlyContinue'"));
        assertTrue(decoded.contains("/api/daemon/runtime-bootstrap/windows"));assertTrue(decoded.contains(ticket));
    }

    @Test void copiedCommandOnlyCarriesRegistrationTicketAndMacOsMapsToDarwin() {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");when(catalog.distributions("darwin")).thenReturn(List.of(distribution("darwin")));
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);var row=new RuntimeInstanceDO();row.setDisplayName("My runtime");when(management.require(actor,9)).thenReturn(row);
        var state=credentials.create();
        String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.authenticate(ticket)).thenReturn(credentials.authenticate(state,ticket));
        when(instances.bootstrapRegistration(actor,9,"req","darwin")).thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"installation",ticket));
        var command=service.command(actor,9,new RuntimeBootstrapService.Renew("req","macos"));
        assertTrue(command.command().contains(" | AUTOWONDER_MANAGED_ROOT=\"${AUTOWONDER_MANAGED_ROOT:-$HOME/.aw-r9}\" /bin/bash -c "));
        assertTrue(command.command().contains("/api/daemon/runtime-bootstrap/macos"));assertTrue(command.command().contains(ticket));
        assertNotNull(command.expiresAt());assertTrue(command.executable());assertFalse(command.toString().contains(ticket));
    }

    @Test void npmCommandPinsRecommendedVersionAndUsesEachPlatformBaseWithSamePortableManifest() {
        when(catalog.usesNpmRegistry()).thenReturn(true);
        when(catalog.recommendedVersion()).thenReturn("0.4.7");
        var d=distribution("darwin"); var m=d.manifest();
        var portable=new RuntimeReleaseController.SignedManifest(1,"0.4.7","darwin","arm64",
                "/api/runtime-artifacts/darwin/arm64/0.4.7",m.digest(),m.entrypoint(),1,"npm-integrity-v1",m.components(),null);
        var actual=new RuntimeBootstrapCatalog.Distribution(d.profile(),portable,new RuntimeBootstrapCatalog.Trust("npm-integrity-v1",""));
        when(catalog.distributions("darwin")).thenReturn(List.of(actual));
        when(catalog.resolve("darwin","arm64")).thenReturn(actual);
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        var row=new RuntimeInstanceDO();row.setDisplayName("Runtime");when(management.require(actor,9)).thenReturn(row);
        var state=credentials.create();String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.authenticate(ticket)).thenReturn(credentials.authenticate(state,ticket));
        var registration=new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"installation",ticket);
        when(instances.registerOnboarding(any(),eq(actor),eq("req"))).thenReturn(registration);
        when(instances.bootstrapRegistration(actor,9,"req","darwin")).thenReturn(registration);
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.bootstrapIdentity(auth,"darwin")).thenReturn(Map.of("installationId","installation","requestId","req"));
        for(String base:List.of("https://one.example","https://two.example/platform")) {
            when(branding.effectivePublicBaseUrl()).thenReturn(base+"/");
            clearInvocations(catalog);
            assertEquals(List.of("macos","linux","windows"),service.capability().supportedOs());
            var created=service.create(actor,new RuntimeBootstrapService.Create("req","Runtime","macos"));
            assertEquals("0.4.7",created.recommendedVersion());
            assertTrue(created.command().startsWith("printf '%s\\n' '正在加载 AutoWonder npm 启动器"));
            assertTrue(created.command().endsWith("NODE_USE_SYSTEM_CA=1 npx -y @alicloud/autowonder-managed@0.4.7 connect --server-url '"+base+"' --token '"+ticket+"'"));
            verify(catalog,never()).distributions(anyString());
            assertTrue(service.script("macos").contains(base+portable.artifactURL()));
            var enrollment=service.enrollment(auth,ticket,new RuntimeBootstrapService.EnrollmentRequest("darwin","arm64"));
            assertEquals(base,enrollment.endpoint());assertSame(portable,enrollment.manifest());
        }
        verify(instances,times(2)).freezeEnrollmentManifest(auth,portable);
        when(catalog.recommendedVersion()).thenReturn("latest");
        assertThrows(IllegalArgumentException.class,()->service.command(actor,9,new RuntimeBootstrapService.Renew("req","macos")));
    }

    @Test void localReinstallationQuotesPathsAndPassesTicketOnlyThroughStdin() throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.usesNpmRegistry()).thenReturn(true);
        when(catalog.recommendedVersion()).thenReturn("0.4.3");
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        var row=new RuntimeInstanceDO();row.setDisplayName("Local client");
        when(management.require(actor,9)).thenReturn(row);
        var state=credentials.create();String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.prepareReinstallation(actor,9,"reinstall-local","darwin"))
                .thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"new-install",ticket));
        when(instances.authenticateInitial(ticket)).thenReturn(credentials.authenticate(state,ticket));
        var root=java.nio.file.Files.createTempDirectory("aw-local-launch-");
        try {
            var marker=root.resolve("injected");
            var launcher=root.resolve("native cli's daemon");
            java.nio.file.Files.writeString(launcher,"#!/bin/sh\n[ \"$AUTOWONDER_MANAGED_ROOT\" = \"$HOME/.aw-r9\" ] || exit 42\nprintf '%s\\n' \"$@\"\nIFS= read -r ticket\nprintf 'stdin:%s\\n' \"$ticket\"\n");
            assertTrue(launcher.toFile().setExecutable(true));
            String archive=root+"/package'$(touch injected).tgz";
            var result=service.reinstallationCommand(actor,9,new RuntimeBootstrapService.Renew("reinstall-local","macos",launcher.toString(),archive));
            assertNull(result.recommendedVersion());assertEquals("9",result.runtimeInstanceId());
            var builder=new ProcessBuilder("/bin/sh","-c",result.command()).directory(root.toFile()).redirectErrorStream(true);
            builder.environment().put("HOME",root.toString());
            builder.environment().remove("AUTOWONDER_MANAGED_ROOT");
            var process=builder.start();
            assertTrue(process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0,process.exitValue());
            assertEquals(List.of("runtime","enroll","--bootstrap-url","https://platform.example.test/api/runtime-control/v1/enrollment",
                    "--ticket-stdin","--package-file",archive,"stdin:"+ticket),new String(process.getInputStream().readAllBytes()).lines().toList());
            assertFalse(java.nio.file.Files.exists(marker));
            assertFalse(result.toString().contains(ticket));
            verify(catalog,never()).recommendedVersion();
        } finally {
            try(var files=java.nio.file.Files.walk(root)){for(var p:files.sorted(java.util.Comparator.reverseOrder()).toList())java.nio.file.Files.delete(p);}
        }
    }

    @Test void localLaunchRejectsPartialRelativeOrUnsafePathsBeforeIssuingCredentials() {
        when(catalog.usesNpmRegistry()).thenReturn(true);when(catalog.recommendedVersion()).thenReturn("0.4.3");
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        for(var input:List.of(new RuntimeBootstrapService.Renew("req","macos","/local/daemon",null),
                new RuntimeBootstrapService.Renew("req","macos",null,"/local/package.tgz"),
                new RuntimeBootstrapService.Renew("req","macos","relative","/local/package.tgz"),
                new RuntimeBootstrapService.Renew("req","macos","/local/../daemon","/local/package.tgz"),
                new RuntimeBootstrapService.Renew("req","macos","/local/daemon","/local/package\n.tgz"),
                new RuntimeBootstrapService.Renew("req",null,"/local/daemon","/local/package.tgz"),
                new RuntimeBootstrapService.Renew("req","windows","/local/daemon","/local/package.tgz"))) {
            var error=assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->service.reinstallationCommand(actor,9,input));
            assertEquals("runtime.bootstrap.local_paths_invalid",error.getMessageKey());
        }
        verifyNoInteractions(instances,management);
        String key="runtime.bootstrap.local_paths_invalid",diagnostic="private local path";
        assertEquals("Local installation requires both canonical absolute launcher and package paths on macOS or Linux.",
                com.aliyun.autowonder.common.i18n.SystemMessages.render(key,null,diagnostic,Locale.US));
        assertEquals("本地安装需要同时提供启动程序和安装包的规范绝对路径，仅支持 macOS 或 Linux。",
                com.aliyun.autowonder.common.i18n.SystemMessages.render(key,null,diagnostic,Locale.SIMPLIFIED_CHINESE));
    }

    @Test void reinstallationUsesTheInitializationCliAndKeepsTheSameRuntimeId() {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.usesNpmRegistry()).thenReturn(true);when(catalog.recommendedVersion()).thenReturn("0.4.3");
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);var row=new RuntimeInstanceDO();row.setDisplayName("Retained");
        when(management.require(actor,9)).thenReturn(row);var state=credentials.create();
        String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.prepareReinstallation(actor,9,"reinstall","darwin")).thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"new-install",ticket));
        when(instances.authenticateInitial(ticket)).thenReturn(credentials.authenticate(state,ticket));
        var result=service.reinstallationCommand(actor,9,new RuntimeBootstrapService.Renew("reinstall","macos"));
        assertEquals("9",result.runtimeInstanceId());
        assertTrue(result.command().contains("printf '%s\\n' '正在加载 AutoWonder npm 启动器"));
        assertTrue(result.command().endsWith("NODE_USE_SYSTEM_CA=1 npx -y @alicloud/autowonder-managed@0.4.3 connect --server-url 'https://platform.example.test' --token '"+ticket+"')"));
        verify(instances,never()).bootstrapRegistration(any(),anyLong(),anyString(),anyString());
    }
    @Test void windowsNpmCommandUsesMainlinePowerShellEncodingForCmdAndPowerShell() {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.usesNpmRegistry()).thenReturn(true);when(catalog.recommendedVersion()).thenReturn("0.4.0");
        when(catalog.distributions("windows")).thenReturn(List.of(distribution("windows")));
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);var row=new RuntimeInstanceDO();row.setDisplayName("Runtime");
        when(management.require(actor,9)).thenReturn(row);var state=credentials.create();
        String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.authenticate(ticket)).thenReturn(credentials.authenticate(state,ticket));
        when(instances.bootstrapRegistration(actor,9,"req","windows")).thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"install",ticket));
        String copied=service.command(actor,9,new RuntimeBootstrapService.Renew("req","windows")).command();
        String prefix="powershell -NoProfile -EncodedCommand ";assertTrue(copied.startsWith(prefix));
        String decoded=new String(Base64.getDecoder().decode(copied.substring(prefix.length())),java.nio.charset.StandardCharsets.UTF_16LE);
        assertFalse(decoded.contains("AUTOWONDER_MANAGED_ROOT"));
        assertTrue(decoded.startsWith("[Console]::Error.WriteLine('正在加载 AutoWonder npm 启动器"));
        assertTrue(decoded.endsWith("$env:NODE_USE_SYSTEM_CA='1'; npx -y @alicloud/autowonder-managed@0.4.0 connect --server-url 'https://platform.example.test' --token '"+ticket+"'"));
    }

    @Test void posixNpmCommandEnablesSystemCaOnlyForItsProcessTreeAndPreservesNodeOptions(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.usesNpmRegistry()).thenReturn(true);when(catalog.recommendedVersion()).thenReturn("0.4.1");
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);var row=new RuntimeInstanceDO();row.setDisplayName("Runtime");
        when(management.require(actor,9)).thenReturn(row);var state=credentials.create();
        String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.authenticate(ticket)).thenReturn(credentials.authenticate(state,ticket));
        for(String os:List.of("darwin","linux")) {
            when(instances.bootstrapRegistration(actor,9,"req",os)).thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"install",ticket));
        }
        var npx=directory.resolve("npx");
        java.nio.file.Files.writeString(npx,"#!/bin/sh\nprintf '%s\\n' \"$NODE_USE_SYSTEM_CA\" \"$NODE_OPTIONS\" \"$@\"\n");
        assertTrue(npx.toFile().setExecutable(true));
        for(String os:List.of("macos","linux")) {
            String command=service.command(actor,9,new RuntimeBootstrapService.Renew("req",os)).command();
            var builder=new ProcessBuilder("bash","-c",command+"\nprintf '%s\\n' \"$NODE_USE_SYSTEM_CA\"\n");
            builder.environment().put("PATH",directory+java.io.File.pathSeparator+builder.environment().get("PATH"));
            builder.environment().put("NODE_OPTIONS","--no-warnings");
            builder.environment().put("NODE_USE_SYSTEM_CA","0");
            var process=builder.start();
            String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
            assertEquals(0,process.waitFor());
            assertEquals(List.of("1","--no-warnings","-y","@alicloud/autowonder-managed@0.4.1","connect","--server-url","https://platform.example.test","--token",ticket,"0"),output.lines().toList());
        }
    }
    private RuntimeInstanceDO retainedDirectoryFixture(String os, String directory) throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.usesNpmRegistry()).thenReturn(true);
        when(catalog.recommendedVersion()).thenReturn("0.4.15");
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        var row=new RuntimeInstanceDO(); row.setId(9L); row.setDisplayName("Retained");
        row.setInstallationId("original-install"); row.setTargetOs(os);
        row.setResourceSummary(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                "installation",Map.of("directory",directory,"installationId","original-install","runtimeInstanceId","9"))));
        when(management.require(actor,9)).thenReturn(row);
        var state=credentials.create();String ticket=credentials.issue(state,1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.prepareReinstallation(eq(actor),eq(9L),anyString(),anyString()))
                .thenReturn(new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(9),"replacement-install",ticket));
        when(instances.authenticateInitial(ticket)).thenReturn(credentials.authenticate(state,ticket));
        return row;
    }

    @Test void reinstallationSelectsOriginalDirectoryEvenWithWrongInheritedRoot(@org.junit.jupiter.api.io.TempDir java.nio.file.Path bin) throws Exception {
        String directory=bin+"/runtime ' $(touch injected) `touch injected-too`";
        retainedDirectoryFixture("darwin",directory);
        var npx=bin.resolve("npx");java.nio.file.Files.writeString(npx,"#!/bin/sh\nprintf '%s\\n' \"$AUTOWONDER_MANAGED_ROOT\" \"$@\"\n");
        assertTrue(npx.toFile().setExecutable(true));
        var result=service.reinstallationCommand(new RuntimeInstanceService.AuthenticatedPrincipal(1,1),9,
                new RuntimeBootstrapService.Renew("reinstall-directory","macos"));
        assertEquals(directory,result.installationDirectory());
        assertTrue(result.command().startsWith("(export AUTOWONDER_MANAGED_ROOT="+RuntimeBootstrapService.sh(directory)+"; "));
        var builder=new ProcessBuilder("/bin/sh","-c",result.command()).directory(bin.toFile());
        builder.environment().put("PATH",bin+java.io.File.pathSeparator+builder.environment().get("PATH"));
        builder.environment().put("AUTOWONDER_MANAGED_ROOT","/wrong/other-runtime");
        var process=builder.start();String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        assertEquals(0,process.waitFor());var lines=output.lines().toList();assertEquals(directory,lines.getFirst());
        assertEquals(List.of("-y","@alicloud/autowonder-managed@0.4.15","connect","--server-url","https://platform.example.test","--token"),lines.subList(1,7));
        assertFalse(java.nio.file.Files.exists(bin.resolve("injected")));assertFalse(java.nio.file.Files.exists(bin.resolve("injected-too")));
        assertFalse(result.toString().contains(directory));
    }

    @Test void reinstallationDoesNotReuseAnotherInstallOrOperatingSystemsDirectory() throws Exception {
        var row=retainedDirectoryFixture("darwin","/Users/test/workspace/original");
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        var moved=service.reinstallationCommand(actor,9,new RuntimeBootstrapService.Renew("new-machine","macos",null,null,false));
        assertNull(moved.installationDirectory());assertTrue(moved.command().contains("$HOME/.aw-r9"));
        assertFalse(moved.command().contains("/Users/test/workspace/original"));
        assertFalse(moved.command().contains(".autowonder/managed"));
        var otherOS=service.reinstallationCommand(actor,9,new RuntimeBootstrapService.Renew("other-os","linux"));
        assertNull(otherOS.installationDirectory());assertFalse(otherOS.command().contains("/Users/test/workspace/original"));
        row.setInstallationId("different-installation");
        var otherInstall=service.reinstallationCommand(actor,9,new RuntimeBootstrapService.Renew("other-install","macos"));
        assertNull(otherInstall.installationDirectory());assertTrue(otherInstall.command().contains("$HOME/.aw-r9"));
        assertFalse(otherInstall.command().contains("/Users/test/workspace/original"));
        row.setInstallationId("original-install");
        for(String directory:List.of("relative/root","/","/Users/test/../other","/Users/test/root\nexport bad=1")) {
            row.setResourceSummary(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                    "installation",Map.of("directory",directory,"installationId","original-install","runtimeInstanceId","9"))));
            var invalid=service.reinstallationCommand(actor,9,new RuntimeBootstrapService.Renew("invalid-directory","macos"));
            assertNull(invalid.installationDirectory());assertTrue(invalid.command().contains("$HOME/.aw-r9"));
            assertFalse(invalid.command().contains(RuntimeBootstrapService.sh(directory)));
        }
    }

    @Test void enrollmentScopeIsOptInAndUsesAuthenticatedRuntimeAddress() throws Exception {
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.REGISTRATION);
        when(instances.bootstrapIdentity(auth,"darwin")).thenReturn(Map.of("installationId","installation","requestId","request"));
        when(catalog.resolve("darwin","arm64")).thenReturn(distribution("darwin"));
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var old=service.enrollment(auth,"fixture-ticket",new RuntimeBootstrapService.EnrollmentRequest("darwin","arm64"));
        assertFalse(mapper.readTree(mapper.writeValueAsBytes(old)).has("instance"));
        var scoped=service.enrollment(auth,"fixture-ticket",new RuntimeBootstrapService.EnrollmentRequest("darwin","arm64",null,true));
        assertEquals(new ManagedProtocol.InstanceRef("installation",ManagedProtocol.Decimal.of(9),ManagedProtocol.Decimal.of(1),ManagedProtocol.Decimal.of(1)),scoped.instance());
        assertFalse(scoped.toString().contains("fixture-ticket"));
    }

    @Test void copiedCommandsSelectIndependentRootsWithoutChangingTheShell(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        var home=java.nio.file.Files.createDirectory(temp.resolve("home ' $(false)"));
        var legacy=java.nio.file.Files.createDirectories(home.resolve(".autowonder/managed"));
        var current=java.nio.file.Files.writeString(legacy.resolve("current.json"),"{\"config\":{\"instanceRef\":{\"runtimeInstanceId\":\"10199\"}}}");
        var npx=java.nio.file.Files.writeString(temp.resolve("npx"),"#!/bin/sh\nprintf '%s\\n' \"$AUTOWONDER_MANAGED_ROOT\"\n");
        assertTrue(npx.toFile().setExecutable(true));
        when(branding.effectivePublicBaseUrl()).thenReturn("https://platform.example.test");
        when(catalog.usesNpmRegistry()).thenReturn(true);
        when(catalog.recommendedVersion()).thenReturn("0.4.15");
        for(long id:List.of(10205L,10206L,10199L)) {
            var row=new RuntimeInstanceDO();row.setId(id);when(management.require(actor,id)).thenReturn(row);
            var state=credentials.create();String ticket=credentials.issue(state,1,id,1,RuntimeCredentialService.Scope.REGISTRATION);
            var registration=new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(id),"install",ticket);
            when(instances.authenticate(ticket)).thenReturn(credentials.authenticate(state,ticket));
            when(instances.authenticateInitial(ticket)).thenReturn(credentials.authenticate(state,ticket));
            when(instances.bootstrapRegistration(eq(actor),eq(id),anyString(),anyString())).thenReturn(registration);
            when(instances.prepareReinstallation(eq(actor),eq(id),anyString(),anyString())).thenReturn(registration);
            for(String os:List.of("macos","linux")) {
                var request=new RuntimeBootstrapService.Renew("req",os);
                for(boolean reinstall:List.of(false,true)) {
                    var command=reinstall?service.reinstallationCommand(actor,id,request):service.command(actor,id,request);
                    for(String override:List.of("",temp+"/explicit ' $(false)")) {
                        var builder=new ProcessBuilder("/bin/sh","-ec",command.command()+"\nprintf 'after=%s\\n' \"$AUTOWONDER_MANAGED_ROOT\"");
                        builder.environment().put("PATH",temp+":/bin:/usr/bin");
                        builder.environment().put("HOME",home.toString());
                        builder.environment().put("AUTOWONDER_MANAGED_ROOT",override);
                        var process=builder.start();
                        var output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
                        assertEquals(0,process.waitFor());
                        var expected=id==10199 && reinstall?legacy:home.resolve(".aw-r"+id);
                        assertEquals(List.of(override.isEmpty()?expected.toString():override,"after="+override),output.lines().toList());
                    }
                }
            }
        }
        assertTrue(java.nio.file.Files.readString(current).contains("10199"));
    }
}
