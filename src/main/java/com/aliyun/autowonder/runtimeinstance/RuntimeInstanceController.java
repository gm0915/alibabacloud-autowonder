package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.access.*;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.common.result.Result;

import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/runtime-instances")
@RequireWorkspaceAccess(
        value = WorkspaceAccessLevel.ADMIN,
        action = "管理运行时",
        actionKey = "access.action.manage_runtime_instances")
public class RuntimeInstanceController {
    private final RuntimeInstanceService service;
    private final RuntimeInstanceOperationService operations;
    @org.springframework.beans.factory.annotation.Autowired private RuntimeManagementService management;

    public RuntimeInstanceController(
            RuntimeInstanceService service, RuntimeInstanceOperationService operations) {
        this.service = service;
        this.operations = operations;
    }

    @org.springframework.beans.factory.annotation.Autowired private RuntimeBootstrapService bootstrap;
    @org.springframework.beans.factory.annotation.Autowired private RuntimeClientMaintenanceService clientMaintenance;
    @GetMapping("/{id}/client-maintenance")
    public Object clientMaintenance(@PathVariable String id) {
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store")
                .body(Result.ok(clientMaintenance.plan(principal(),RuntimeControlController.decimal(id))));
    }
    @PostMapping("/bootstrap")
    public Object bootstrap(@RequestBody RuntimeBootstrapService.Create request) { return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(Result.ok(bootstrap.create(principal(),request))); }
    @PostMapping("/{id}/bootstrap-command")
    public Object bootstrapCommand(@PathVariable String id,@RequestBody RuntimeBootstrapService.Renew request) {
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(Result.ok(bootstrap.command(principal(),RuntimeControlController.decimal(id),request)));
    }
    @PostMapping("/{id}/reinstallation-command")
    public Object reinstallationCommand(@PathVariable String id,@RequestBody RuntimeBootstrapService.Renew request) {
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store")
                .body(Result.ok(bootstrap.reinstallationCommand(principal(),RuntimeControlController.decimal(id),request)));
    }

    @PostMapping("/onboarding")
    public Object onboarding(@RequestBody RuntimeManagementService.OnboardingRequest request) {return Result.ok(management.onboarding(principal(),request));}

    @PostMapping
    public Object register(@RequestBody RuntimeInstanceService.RegistrationRequest request) {
        return Result.ok(service.register(request, principal()));
    }

    public record Operation(
            String requestId, String operationType, String targetRelease, String targetDigest) {}

    @PostMapping("/{id}/operations")
    public Object operation(@PathVariable String id, @RequestBody Operation request) {
        if("UPGRADE".equals(request.operationType()) && request.targetRelease()==null && request.targetDigest()==null) {
            long instance=RuntimeControlController.decimal(id);
            var target=clientMaintenance.plan(principal(),instance);
            return Result.ok(RuntimeControlController.snapshot(clientMaintenance.upgrade(principal(),instance,
                    new RuntimeClientMaintenanceService.Upgrade(request.requestId(),target.targetVersion(),target.targetDigest()))));
        }
        return Result.ok(RuntimeControlController.snapshot(
                operations.requestByPrincipal(
                        RuntimeControlController.decimal(id),
                        principal(),
                        new RuntimeInstanceOperationService.OperationRequest(
                                request.requestId,
                                request.operationType,
                                request.targetRelease,
                                request.targetDigest))));
    }

    @GetMapping
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_ONLY, action = "查看运行时", actionKey = "access.action.view_runtime_instances")
    public Object list(@RequestParam(defaultValue = "0") String afterId) {
        return Result.ok(management.summaries(service.list(principal(), RuntimeControlController.decimal(afterId))));
    }
    @GetMapping("/installation-contract")
    public Object installationContract() {
        var contract=management.installationContract();
        if(bootstrap==null)return Result.ok(contract);
        var result=new java.util.LinkedHashMap<String,Object>();
        result.put("newManagedInstall",contract.newManagedInstall());result.put("legacyMigration",contract.legacyMigration());
        result.put("neutralProviderPath",contract.neutralProviderPath());result.put("onboarding",contract.onboarding());
        result.put("bootstrap",bootstrap.capability());return Result.ok(result);
    }
    @DeleteMapping("/{id}")
    public Object delete(@PathVariable String id) {
        management.delete(principal(),RuntimeControlController.decimal(id));
        return Result.ok(null);
    }
    @GetMapping("/{id}")
    public Object detail(@PathVariable String id,@RequestParam(defaultValue="0") String afterBinding,
            @RequestParam(defaultValue="0") String afterOperation) {
        return Result.ok(management.detail(principal(),RuntimeControlController.decimal(id),RuntimeControlController.decimal(afterBinding),RuntimeControlController.decimal(afterOperation)));
    }
    @PostMapping("/{id}/qca-models")
    public Object qcaModels(@PathVariable String id, @RequestBody QcaBindingService.ModelCatalogRequest request) {
        var models = management.qcaModels(principal(), RuntimeControlController.decimal(id), request);
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(Result.ok(Map.of("models", models)));
    }
    @PostMapping("/{id}/qca-environments")
    public Object qcaEnvironments(@PathVariable String id, @RequestBody QcaBindingService.ModelCatalogRequest request) {
        var environments = management.qcaEnvironments(principal(), RuntimeControlController.decimal(id), request);
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(Result.ok(Map.of("environments", environments)));
    }
    @PostMapping("/{id}/bindings")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "创建执行智能体", actionKey = "access.action.create_runtime_worker")
    public Object createBinding(@PathVariable String id,@RequestBody RuntimeManagementService.CreateBinding request) {
        if(request!=null && request.executor()!=null && "QODER_CLOUD_AGENT".equals(request.executor().getClientKind()))
            return Result.ok(management.createRuntimeBinding(principal(),RuntimeControlController.decimal(id),AutoWonderContext.get().getUserId(),request));
        if(request!=null && (request.providerPat()!=null || request.providerRegion()!=null || request.providerEndpoint()!=null || request.providerEnvironmentId()!=null || request.providerTunnelId()!=null || request.providerVaultIds()!=null)) throw QcaBindingService.failure("config_invalid");
        return Result.ok(management.createBinding(principal(),RuntimeControlController.decimal(id),AutoWonderContext.get().getUserId(),request));
    }

    private RuntimeInstanceService.AuthenticatedPrincipal principal() {
        Long workspace = AutoWonderContext.get().getCurrentWorkspaceId();
        if (workspace == null) throw new SecurityException("workspace required");
        return new RuntimeInstanceService.AuthenticatedPrincipal(workspace, workspace);
    }
}
