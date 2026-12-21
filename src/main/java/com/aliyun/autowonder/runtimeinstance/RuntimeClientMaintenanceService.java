package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.executor.RuntimeVersion;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;

/** Maintenance uses the installation's retained machine identity, never a new registration ticket. */
@Service
public class RuntimeClientMaintenanceService {
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper();
    public record Active(String requestId, String operationType, String phase, String targetRelease, String targetDigest) {}
    public record Plan(String runtimeInstanceId, String installationId, String endpoint, String os,
            String currentVersion, String recommendedVersion, String targetVersion, String targetDigest,
            String action, String reason, boolean managerOnline, String managerEpoch, String lifecycleState,
            Active activeOperation, Active observedOperation, String command, String installationDirectory) {}
    public record Upgrade(String requestId, String targetRelease, String targetDigest) {}
    private final RuntimeInstanceService instances;
    private final RuntimeInstanceOperationService operations;
    private final RuntimeReleaseController releases;
    private final RuntimeManagementService management;
    private final PlatformBrandingService branding;
    public RuntimeClientMaintenanceService(RuntimeInstanceService instances, RuntimeInstanceOperationService operations,
            RuntimeReleaseController releases, RuntimeManagementService management, PlatformBrandingService branding) {
        this.instances=instances; this.operations=operations; this.releases=releases; this.management=management; this.branding=branding;
    }
    public Plan plan(RuntimeInstanceService.AuthenticatedPrincipal principal, long id) {
        return plan(new InstanceAuth(principal.tenantId(),id,principal.workspaceId(),Scope.MANAGER));
    }
    public Plan plan(InstanceAuth auth) {
        return plan(auth,null);
    }
    public Plan plan(InstanceAuth auth,String requestId) {
        RuntimeInstanceService.requireScope(auth,Scope.MANAGER);
        var row=instances.require(auth,false);
        var original=instances.manifest(row);
        var summary=management.summary(row);
        var op=operations.activeOperation(auth);
        Active active=op==null?null:new Active(op.getRequestId(),op.getOperationType(),op.getPhase(),op.getTargetRelease(),op.getTargetDigest());
        var observed=requestId==null?null:operations.requestedOperation(auth,requestId);
        Active watched=observed==null?null:new Active(observed.getRequestId(),observed.getOperationType(),observed.getPhase(),observed.getTargetRelease(),observed.getTargetDigest());
        String current=row.getObservedRelease();
        String recommendation=releases.recommendedVersion();
        String target=null,digest=null,reason=null,action="RECONNECT";
        if(active!=null && "UPGRADE".equals(active.operationType())) {
            target=active.targetRelease();digest=active.targetDigest();action="UPGRADE";
        } else if(RuntimeVersion.isBehind(current,recommendation)) {
            try {var release=releases.recommended(original.os(),original.arch());target=release.releaseKey();digest=release.digest();action="UPGRADE";}
            catch(RuntimeException unavailable) {reason="RELEASE_UNAVAILABLE";}
        } else reason=current!=null && current.matches("(?i)v?[0-9]+\\.[0-9]+\\.[0-9]+")?"NO_NEWER_RELEASE":"VERSION_UNKNOWN";
        if(active!=null && !"UPGRADE".equals(active.operationType())) reason="OPERATION_ACTIVE";
        String endpoint=RuntimeBootstrapCatalog.secureURL(branding.effectivePublicBaseUrl().replaceAll("/+$",""));
        String command=null;
        String installationDirectory=RuntimeInstallationDirectory.reported(row);
        if(foreground(row) && java.util.Set.of("darwin","linux").contains(original.os())) {
            command="\"$AUTOWONDER_MANAGED_ROOT/autowonder-daemon\" runtime maintain --server-url "
                    +RuntimeBootstrapService.sh(endpoint)+" --runtime-instance-id "+RuntimeBootstrapService.sh(Long.toString(row.getId()))
                    +" --installation-id "+RuntimeBootstrapService.sh(row.getInstallationId())+" --action "+RuntimeBootstrapService.sh(action);
            if("UPGRADE".equals(action))command+=" --version "+RuntimeBootstrapService.sh(target)+" --digest "+RuntimeBootstrapService.sh(digest);
            String guide=com.aliyun.autowonder.common.i18n.SystemMessages.render(installationDirectory==null?"runtime.client_maintenance.directory_guide":"runtime.client_maintenance.reported_directory_guide",new Object[]{Long.toString(row.getId()),row.getInstallationId()},"Run this command on the original machine.");
            command="printf '%s\\n' "+RuntimeBootstrapService.sh(guide)+"; "
                    +RuntimeInstallationDirectory.inOriginalDirectory(row.getId(),installationDirectory,
                    "printf '%s\\n' \"AUTOWONDER_MANAGED_ROOT=$AUTOWONDER_MANAGED_ROOT\"; "+command);
        } else if("darwin".equals(original.os())) {
            String url=endpoint+"/api/daemon/runtime-bootstrap/maintenance/macos";
            String loader="set -e; script=$(/usr/bin/curl --fail --silent --show-error --max-time 30 --max-filesize 131072 \"$1\"); shift; /bin/bash -c \"$script\" -- \"$@\"";
            command="/bin/bash -c "+RuntimeBootstrapService.sh(loader)+" -- "+RuntimeBootstrapService.sh(url)+" "
                    +RuntimeBootstrapService.sh(endpoint)+" "+RuntimeBootstrapService.sh(Long.toString(row.getId()))+" "
                    +RuntimeBootstrapService.sh(row.getInstallationId())+" "+RuntimeBootstrapService.sh(action)+" "
                    +RuntimeBootstrapService.sh(Objects.toString(target,""))+" "+RuntimeBootstrapService.sh(Objects.toString(digest,""));
        } else reason="OS_UNSUPPORTED";
        return new Plan(Long.toString(row.getId()),row.getInstallationId(),endpoint,original.os(),current,recommendation,target,digest,
                action,reason,summary.managerOnline(),String.valueOf(row.getManagerEpoch()),row.getLifecycleState(),active,watched,command,installationDirectory);
    }
    private static boolean foreground(RuntimeInstanceDO row) {
        try {var summary=JSON.readTree(Objects.toString(row.getResourceSummary(),"{}"));return summary!=null && "foreground".equals(summary.path("runtimeMode").asText());}
        catch(java.io.IOException invalid) {return false;}
    }
    @Transactional
    public RuntimeInstanceOperationDO upgrade(InstanceAuth auth, Upgrade request) {
        if(request==null) throw new BizException(ErrorCode.PARAM_INVALID);
        RuntimeInstanceService.validRequestId(request.requestId());
        var plan=plan(auth);
        if(!"UPGRADE".equals(plan.action()) || !Objects.equals(request.targetRelease(),plan.targetVersion())
                || !Objects.equals(request.targetDigest(),plan.targetDigest())) throw changed();
        if(plan.activeOperation()!=null) {
            if(!"UPGRADE".equals(plan.activeOperation().operationType())) throw changed();
            return operations.requestedOperation(auth,plan.activeOperation().requestId());
        }
        var row=instances.require(auth,false);var original=instances.manifest(row);
        return operations.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest(request.requestId(),"UPGRADE",request.targetRelease(),request.targetDigest()),original.os(),original.arch());
    }
    @Transactional
    public RuntimeInstanceOperationDO upgrade(RuntimeInstanceService.AuthenticatedPrincipal principal,long id,Upgrade request) {
        return upgrade(new InstanceAuth(principal.tenantId(),id,principal.workspaceId(),Scope.MANAGER),request);
    }
    private static BizException changed() {
        return BizException.keyed(ErrorCode.CONFLICT,"runtime.client_maintenance.target_changed",new Object[0],"runtime maintenance target changed or an operation is active");
    }
    public String script(String os) {
        if(!"macos".equals(os)) throw new IllegalArgumentException("unsupported maintenance OS");
        try(var input=getClass().getResourceAsStream("/runtime/client-maintenance-macos.py")) {
            if(input==null)throw new IllegalStateException("maintenance script missing");
            String python=new String(input.readAllBytes(),StandardCharsets.UTF_8);
            return "set -euo pipefail\nmaintenance_main() {\n/usr/bin/python3 - \"$@\" <<'AW_MAINTENANCE_PY'\n"+python+
                    "\nAW_MAINTENANCE_PY\n}\nif [ \"$(id -u)\" -ne 0 ]; then\n  exec sudo /bin/bash -c \"$(declare -f maintenance_main); maintenance_main \\\"\\$@\\\"\" -- \"$@\"\nfi\nmaintenance_main \"$@\"\n";
        } catch(java.io.IOException failure) {throw new IllegalStateException("maintenance script unavailable",failure);}
    }
}
