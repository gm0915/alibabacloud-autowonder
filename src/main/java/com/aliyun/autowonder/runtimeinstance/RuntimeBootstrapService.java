package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

@Service
public class RuntimeBootstrapService {
    public record Create(String requestId,String displayName,String os,String launcherPath,String packageFile) {
        public Create(String requestId,String displayName,String os){this(requestId,displayName,os,null,null);}
    }
    public record Renew(String requestId,String os,String launcherPath,String packageFile,Boolean useOriginalDirectory) {
        public Renew(String requestId,String os){this(requestId,os,null,null,null);}
        public Renew(String requestId,String os,String launcherPath,String packageFile){this(requestId,os,launcherPath,packageFile,null);}
    }
    public record Capability(boolean available,List<String> supportedOs) {}
    public record Command(String runtimeInstanceId,String displayName,String os,String command,boolean executable,String expiresAt,String recommendedVersion,String installationDirectory) {
        public Command(String id,String name,String os,String command,boolean executable,String expiresAt,String version){this(id,name,os,command,executable,expiresAt,version,null);}
        @Override public String toString(){return "Command[REDACTED]";}
    }
    public record LocalPackage(RuntimeReleaseController.SignedManifest manifest,RuntimeBootstrapCatalog.Trust trust,RuntimeBootstrapCatalog.Dependencies dependencies) {
        @Override public String toString(){return "LocalPackage[REDACTED]";}
    }
    public record EnrollmentRequest(String os,String arch,LocalPackage localPackage,Boolean includeInstance) {
        public EnrollmentRequest(String os,String arch){this(os,arch,null,null);}
        public EnrollmentRequest(String os,String arch,LocalPackage localPackage){this(os,arch,localPackage,null);}
    }
    public record Enrollment(String schema,String endpoint,String installationId,String requestId,String registrationCredential,
            RuntimeBootstrapCatalog.Trust trust,RuntimeReleaseController.SignedManifest manifest,@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ManagedProtocol.InstanceRef instance, RuntimeBootstrapCatalog.Dependencies dependencies) {
        @Override public String toString(){return "Enrollment[REDACTED]";}
    }
    private final RuntimeInstanceService instances;
    private final RuntimeManagementService management;
    private final RuntimeBootstrapCatalog catalog;
    private final PlatformBrandingService branding;
    public RuntimeBootstrapService(RuntimeInstanceService instances,RuntimeManagementService management,
            RuntimeBootstrapCatalog catalog,PlatformBrandingService branding) {
        this.instances=instances;this.management=management;this.catalog=catalog;this.branding=branding;
    }
    public Capability capability() {
        var supported=new ArrayList<String>();
        for(String os:List.of("macos","linux","windows")) {
            try { requireOS(os); supported.add(os); }
            catch(RuntimeException unavailable) { /* Fail closed per OS; existing executor availability is independent. */ }
        }
        return new Capability(!supported.isEmpty(),List.copyOf(supported));
    }
    @Transactional
    public Command create(RuntimeInstanceService.AuthenticatedPrincipal actor,Create request) {
        if(request==null)throw new IllegalArgumentException("bootstrap request required");
        RuntimeInstanceService.validRequestId(request.requestId());
        requireLaunchOS(request.os(),request.launcherPath(),request.packageFile());
        String installation;
        try { installation="bootstrap-"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                (actor.tenantId()+":"+actor.workspaceId()+":"+request.requestId()).getBytes(StandardCharsets.UTF_8))).substring(0,48); }
        catch(Exception impossible){throw new IllegalStateException(impossible);}
        var registration=instances.registerOnboarding(new RuntimeInstanceService.RegistrationRequest(installation,request.displayName()),actor,request.requestId());
        return command(actor,registration.runtimeInstanceId().value(),new Renew(request.requestId(),request.os(),request.launcherPath(),request.packageFile()));
    }
    @Transactional
    public Command command(RuntimeInstanceService.AuthenticatedPrincipal actor,long id,Renew request) {
        return command(actor,id,request,false);
    }
    @Transactional
    public Command reinstallationCommand(RuntimeInstanceService.AuthenticatedPrincipal actor,long id,Renew request) {
        return command(actor,id,request,true);
    }
    private Command command(RuntimeInstanceService.AuthenticatedPrincipal actor,long id,Renew request,boolean replace) {
        if(request==null)throw new IllegalArgumentException("bootstrap request required");
        requireLaunchOS(request.os(),request.launcherPath(),request.packageFile());
        var row=management.require(actor,id);
        boolean original=replace && !Boolean.FALSE.equals(request.useOriginalDirectory()) && !"windows".equals(request.os());
        String directory=original && nativeOS(request.os()).equals(RuntimeInstallationDirectory.reportedOs(row))
                ?RuntimeInstallationDirectory.reported(row):null;
        var registration=replace?instances.prepareReinstallation(actor,id,request.requestId(),nativeOS(request.os()))
                :instances.bootstrapRegistration(actor,id,request.requestId(),nativeOS(request.os()));
        String token=registration.registrationCredential();
        String url=baseURL()+"/api/daemon/runtime-bootstrap/"+request.os();
        String command;
        String version = null;
        String root=original?"":RuntimeInstallationDirectory.defaultAssignment(id)+" ";
        if(request.launcherPath()!=null) {
            command="printf '%s\\n' "+sh(token)+" | "+root+sh(request.launcherPath())
                    +" runtime enroll --bootstrap-url "+sh(baseURL()+"/api/runtime-control/v1/enrollment")
                    +" --ticket-stdin --package-file "+sh(request.packageFile());
        } else if(catalog.usesNpmRegistry()) {
            version=catalog.recommendedVersion();
            NpmRuntimeReleaseReader.target(version,nativeOS(request.os()),"amd64");
            command="npx -y @alicloud/autowonder-managed@"+version+" connect --server-url "
                    +(request.os().equals("windows")?ps(baseURL()):sh(baseURL()))+" --token "
                    +(request.os().equals("windows")?ps(token):sh(token));
            // Node 22.19+ supports this equivalent of --use-system-ca. Unlike NODE_OPTIONS,
            // it preserves the caller's Node flags and is safely ignored by older Node versions.
            command=request.os().equals("windows")?"$env:NODE_USE_SYSTEM_CA='1'; "+command
                    :root+"NODE_USE_SYSTEM_CA=1 "+command;
            String loading=progressMessage("loading_npm");
            command=request.os().equals("windows")?"[Console]::Error.WriteLine("+ps(loading)+"); "+command
                    :"printf '%s\\n' "+sh(loading)+" >&2; "+command;
            if(request.os().equals("windows")) command="powershell -NoProfile -EncodedCommand "
                    +Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_16LE));
        } else command=request.os().equals("windows")
                ? "powershell -NoProfile -EncodedCommand "+Base64.getEncoder().encodeToString(
                        ("$ProgressPreference='SilentlyContinue'; $ErrorActionPreference='Stop'; & ([ScriptBlock]::Create((Invoke-WebRequest -UseBasicParsing -Uri "+ps(url)+").Content)) "+ps(token)).getBytes(StandardCharsets.UTF_16LE))
                : "printf '%s\\n' "+sh(token)+" | "+root+"/bin/bash -c "+sh("set -e; installer=$(curl --fail --silent --show-error "+sh(url)+"); /bin/bash -c \"$installer\"");
        if(original) command=RuntimeInstallationDirectory.inOriginalDirectory(id,directory,command);
        return new Command(Long.toString(id),row.getDisplayName(),request.os(),command,true,
                Instant.ofEpochSecond((replace?instances.authenticateInitial(token):instances.authenticate(token)).credentialExpiresAt()).toString(),version,directory);
    }
    public Enrollment enrollment(RuntimeCredentialService.InstanceAuth auth,String token,EnrollmentRequest request) {
        if(request==null)throw new IllegalArgumentException("enrollment request required");
        var identity=instances.bootstrapIdentity(auth,request.os());
        var distribution=request.localPackage()==null?catalog.resolve(request.os(),request.arch()):localDistribution(request);
        instances.freezeEnrollmentManifest(auth,distribution.manifest());
        return new Enrollment("managed-enrollment/v1",baseURL(),identity.get("installationId"),identity.get("requestId"),token,
                distribution.trust(),distribution.manifest(),Boolean.TRUE.equals(request.includeInstance())?new ManagedProtocol.InstanceRef(identity.get("installationId"),ManagedProtocol.Decimal.of(auth.instanceId()),ManagedProtocol.Decimal.of(auth.tenantId()),ManagedProtocol.Decimal.of(auth.workspaceId())):null,distribution.profile().dependencies());
    }
    private void requireLaunchOS(String os,String launcher,String archive) {
        validateLocalLaunch(os,launcher,archive);
        if(launcher==null)requireOS(os);
        else baseURL();
    }
    private static void validateLocalLaunch(String os,String launcher,String archive) {
        if(launcher==null && archive==null)return;
        boolean valid="macos".equals(os)||"linux".equals(os);
        for(String value:Arrays.asList(launcher,archive)) {
            if(value==null || value.isBlank() || value.length()>4096 || !value.startsWith("/")
                    || value.chars().anyMatch(c->c<32 || c==127) || value.equals("/")) {
                valid=false;continue;
            }
            if(!java.nio.file.Path.of(value).normalize().toString().equals(value))valid=false;
        }
        if(!valid)throw com.aliyun.autowonder.common.error.BizException.keyed(
                com.aliyun.autowonder.common.error.ErrorCode.PARAM_INVALID,
                "runtime.bootstrap.local_paths_invalid",null,"local bootstrap requires canonical absolute launcher and package paths on macOS or Linux");
    }
    private RuntimeBootstrapCatalog.Distribution localDistribution(EnrollmentRequest request) {
        var local=request.localPackage();var m=local.manifest();var trust=local.trust();var d=local.dependencies();
        if(m==null || trust==null || d==null || !"local-install-v1".equals(m.keyId())
                || !m.keyId().equals(trust.keyId()) || !Objects.equals(request.os(),m.os())
                || !Objects.equals(request.arch(),m.arch()) || m.releaseKey()==null || m.releaseKey().length()>128
                || m.artifactURL()==null || !m.artifactURL().startsWith("/api/runtime-artifacts/")
                || trust.publicKey()==null || trust.publicKey().length()>64 || m.signature()==null || m.signature().length()>128)
            throw new IllegalArgumentException("invalid local package identity");
        var unsigned=new RuntimeReleaseController.UnsignedManifest(m.schema(),m.releaseKey(),m.os(),m.arch(),m.artifactURL(),m.digest(),m.entrypoint(),m.bootstrapABI(),m.keyId(),m.components());
        RuntimeReleaseController.validate(unsigned);
        try {
            byte[] raw=Base64.getDecoder().decode(trust.publicKey());
            byte[] signature=Base64.getDecoder().decode(m.signature());
            if(raw.length!=32 || signature.length!=64)throw new IllegalArgumentException("invalid local package signature");
            byte[] prefix=java.util.HexFormat.of().parseHex("302a300506032b6570032100");
            byte[] der=Arrays.copyOf(prefix,prefix.length+raw.length);System.arraycopy(raw,0,der,prefix.length,raw.length);
            var key=java.security.KeyFactory.getInstance("Ed25519").generatePublic(new java.security.spec.X509EncodedKeySpec(der));
            var verifier=java.security.Signature.getInstance("Ed25519");verifier.initVerify(key);verifier.update(RuntimeReleaseController.signingBytes(unsigned));
            if(!verifier.verify(signature))throw new IllegalArgumentException("invalid local package signature");
        } catch(java.security.GeneralSecurityException invalid) {throw new IllegalArgumentException("invalid local package signature",invalid);}
        var paths=new HashSet<String>();m.components().forEach(c->paths.add(c.path()));
        if(d.qoderProvider()==null || !Set.of("qoder","qodercn").contains(d.qoderProvider()))
            throw new IllegalArgumentException("invalid local package provider");
        RuntimeBootstrapCatalog.safePath(d.nodePath());
        RuntimeBootstrapCatalog.safePath(d.qoderPath());
        RuntimeBootstrapCatalog.safePath(d.caPath());
        RuntimeBootstrapCatalog.safePath(d.helperRoot());
        String parent=d.helperRoot().contains("/")?d.helperRoot().substring(0,d.helperRoot().lastIndexOf('/')+1):"";
        for(String path:List.of(d.nodePath(),d.qoderPath(),d.caPath(),d.helperRoot()+"/workitem-upload.js",d.helperRoot()+"/workitem-download.js",parent+"bin/qoder-bootstrap.js")) {
            RuntimeBootstrapCatalog.safePath(path);
            if(!paths.contains(path))throw new IllegalArgumentException("local package dependency is not pinned");
        }
        String ext=m.os().equals("windows")?".exe":"";String daemon=null;
        // Native credits releases no longer contain a token proxy. Historical
        // proxy files remain signed components but are not an enrollment prerequisite.
        for(String name:List.of("autowonder-manager"+ext,"autowonder-shell"+ext,"autowonder-daemon"+ext)) {
            var matching=paths.stream().filter(p->!p.startsWith("dependencies/") && name.equals(p.substring(p.lastIndexOf('/')+1))).toList();
            if(matching.size()!=1 || name.startsWith("autowonder-manager") && !matching.getFirst().equals(m.entrypoint()))
                throw new IllegalArgumentException("incomplete local managed package");
            if(name.startsWith("autowonder-daemon"))daemon=matching.getFirst();
        }
        return new RuntimeBootstrapCatalog.Distribution(new RuntimeBootstrapCatalog.Profile(m.os(),m.arch(),m.releaseKey(),daemon,d),m,trust);
    }
    public String script(String uiOS) {
        String os=nativeOS(uiOS); var distributions=catalog.distributions(os);
        if(distributions.isEmpty())throw new ManagedCompatibilityGate.Unavailable("bootstrap unavailable");
        return os.equals("windows")?windowsScript(distributions):unixScript(distributions);
    }
    private String unixScript(List<RuntimeBootstrapCatalog.Distribution> distributions) {
        StringBuilder s=new StringBuilder("set -euo pipefail\numask 077\nIFS= read -r ticket\ncase \"$(uname -m)\" in\n  x86_64) arch=amd64;;\n  aarch64|arm64) arch=arm64;;\n  *) exit 64;;\nesac\ncase \"$arch\" in\n");
        for(var d:distributions)s.append(d.profile().arch()).append(") url=").append(sh(artifactURL(d.manifest()))).append("; digest=").append(sh(d.manifest().digest())).append("; component=").append(sh(d.profile().daemonPath())).append(";;\n");
        s.append("*) exit 64;;\nesac\nwork=$(mktemp -d \"$HOME/.autowonder-bootstrap.XXXXXXXX\")\ntrap 'rm -rf \"$work\"' EXIT\n");
        unixProgress(s,"download_launcher");
        s.append("curl --fail --progress-bar --show-error --output \"$work/release.tar.gz\" \"$url\"\n");
        unixProgress(s,"verify_launcher");
        s.append("if command -v sha256sum >/dev/null 2>&1; then actual=$(sha256sum \"$work/release.tar.gz\"); else actual=$(shasum -a 256 \"$work/release.tar.gz\"); fi\n[ \"${actual%% *}\" = \"$digest\" ] || exit 65\n[ \"$(tar -tzf \"$work/release.tar.gz\" | awk -v p=\"$component\" '$0 == p {n++} END {print n+0}')\" = 1 ] || exit 65\ntar -xOzf \"$work/release.tar.gz\" -- \"$component\" > \"$work/daemon\"\nchmod 700 \"$work/daemon\"\n");
        unixProgress(s,"start_runtime");
        s.append("printf '%s\\n' \"$ticket\" | \"$work/daemon\" runtime enroll --bootstrap-url ")
                .append(sh(baseURL()+"/api/runtime-control/v1/enrollment")).append(" --ticket-stdin\n");
        return s.toString();
    }
    private static String progressMessage(String stage) {
        return SystemMessages.render("runtime.bootstrap.progress."+stage,null,"Preparing AutoWonder runtime.");
    }
    private static void unixProgress(StringBuilder script,String stage) {
        script.append("printf '%s\\n' ").append(sh(progressMessage(stage))).append(" >&2\n");
    }
    private String windowsScript(List<RuntimeBootstrapCatalog.Distribution> distributions) {
        StringBuilder s=new StringBuilder("param([Parameter(Mandatory=$true)][string]$Ticket)\n$ErrorActionPreference='Stop'\n$ProgressPreference='SilentlyContinue'\n$arch=[System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString().ToLowerInvariant()\nif ($arch -eq 'x64') {$arch='amd64'}\nswitch ($arch) {\n");
        for(var d:distributions)s.append(ps(d.profile().arch())).append(" {$url=").append(ps(artifactURL(d.manifest()))).append("; $digest=").append(ps(d.manifest().digest())).append("; $component=").append(ps(d.profile().daemonPath())).append("}\n");
        s.append("default {throw 'Unsupported architecture'}\n}\n$work=Join-Path ([IO.Path]::GetTempPath()) ([Guid]::NewGuid().ToString('N'))\n[IO.Directory]::CreateDirectory($work) | Out-Null\n$acl=New-Object System.Security.AccessControl.DirectorySecurity\n$acl.SetAccessRuleProtection($true,$false)\n$current=[Security.Principal.WindowsIdentity]::GetCurrent().User\n$acl.SetOwner($current)\nforeach ($sid in @($current,(New-Object Security.Principal.SecurityIdentifier('S-1-5-18')),(New-Object Security.Principal.SecurityIdentifier('S-1-5-32-544')))) {\n$rule=New-Object Security.AccessControl.FileSystemAccessRule($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow')\n$acl.AddAccessRule($rule)\n}\nSet-Acl -LiteralPath $work -AclObject $acl\ntry {\n$archive=Join-Path $work 'release.tar.gz'\n[Console]::Error.WriteLine(").append(ps(progressMessage("download_launcher"))).append(");\nInvoke-WebRequest -UseBasicParsing -Uri $url -OutFile $archive\n[Console]::Error.WriteLine(").append(ps(progressMessage("verify_launcher"))).append(");\nif ((Get-FileHash -Algorithm SHA256 $archive).Hash.ToLowerInvariant() -ne $digest) {throw 'Artifact digest mismatch'}\n$entries=@(& tar -tzf $archive)\nif ($LASTEXITCODE -ne 0 -or @($entries | Where-Object {$_ -ceq $component}).Count -ne 1) {throw 'Invalid launcher component'}\n& tar -xzf $archive -C $work -- $component\nif ($LASTEXITCODE -ne 0) {throw 'Launcher extraction failed'}\n$launcher=Join-Path $work $component\n$endpoint=").append(ps(baseURL()+"/api/runtime-control/v1/enrollment")).append("\n[Console]::Error.WriteLine(").append(ps(progressMessage("start_runtime"))).append(");\n$isAdmin=([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)\nif ($isAdmin) {\n$Ticket | & $launcher runtime enroll --bootstrap-url $endpoint --ticket-stdin\nif ($LASTEXITCODE -ne 0) {throw 'Enrollment failed'}\n} else {\n$ticketPath=Join-Path $work 'registration.ticket'\n[IO.File]::WriteAllText($ticketPath,$Ticket,(New-Object Text.UTF8Encoding($false)))\n$arguments=@('runtime','enroll','--bootstrap-url',('\"'+$endpoint+'\"'),'--ticket-file',('\"'+$ticketPath+'\"'))\n$child=Start-Process -FilePath $launcher -Verb RunAs -ArgumentList $arguments -Wait -PassThru\nif ($child.ExitCode -ne 0) {throw 'Enrollment failed'}\n}\n} finally {Remove-Item -Recurse -Force $work}\n");
        return s.toString();
    }
    private void requireOS(String os) {
        baseURL();
        String target = nativeOS(os);
        if (catalog.usesNpmRegistry()) {
            NpmRuntimeReleaseReader.target(catalog.recommendedVersion(), target, "amd64");
            return;
        }
        if(catalog.distributions(target).isEmpty())throw new ManagedCompatibilityGate.Unavailable("bootstrap unavailable");
    }
    private String artifactURL(RuntimeReleaseController.SignedManifest manifest) {
        if (!manifest.artifactURL().startsWith("/")) return RuntimeBootstrapCatalog.secureURL(manifest.artifactURL());
        String path=RuntimeReleaseController.portableArtifactPath(manifest.releaseKey(),manifest.os(),manifest.arch());
        if (!path.equals(manifest.artifactURL())) throw new IllegalArgumentException("invalid portable artifact path");
        return baseURL()+path;
    }
    private String baseURL(){return RuntimeBootstrapCatalog.secureURL(branding.effectivePublicBaseUrl().replaceAll("/+$", ""));}
    static String nativeOS(String os){if("macos".equals(os))return "darwin";if("linux".equals(os)||"windows".equals(os))return os;throw new IllegalArgumentException("unsupported operating system");}
    static String sh(String value){return "'"+value.replace("'","'\"'\"'")+"'";}
    static String ps(String value){return "'"+value.replace("'","''")+"'";}
}
