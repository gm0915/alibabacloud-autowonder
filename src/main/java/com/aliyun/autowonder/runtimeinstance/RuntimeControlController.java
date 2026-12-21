package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/runtime-control/v1")
public class RuntimeControlController {
    @org.springframework.beans.factory.annotation.Autowired private RuntimeClientMaintenanceService clientMaintenance;
    @GetMapping("/client-maintenance")
    public Object clientMaintenance(HttpServletRequest request,@RequestParam(required=false) String requestId) {return clientMaintenance.plan(auth(request),requestId);}
    @PostMapping("/client-maintenance/upgrade")
    public Object clientUpgrade(HttpServletRequest request,@RequestBody RuntimeClientMaintenanceService.Upgrade body) {
        return snapshot(clientMaintenance.upgrade(auth(request),body));
    }
    private final RuntimeInstanceService instances;
    private final RuntimeInstanceOperationService operations;

    public RuntimeControlController(
            RuntimeInstanceService instances, RuntimeInstanceOperationService operations) {
        this.instances = instances;
        this.operations = operations;
    }

    @org.springframework.beans.factory.annotation.Autowired private RuntimeBootstrapService bootstrap;
    @PostMapping("/enrollment")
    public Object enrollment(HttpServletRequest request, @RequestBody RuntimeBootstrapService.EnrollmentRequest body) {
        String authorization=request.getHeader("Authorization");
        return ResponseEntity.ok().header("Cache-Control","no-store").body(bootstrap.enrollment(auth(request),authorization.substring(7),body));
    }

    public record Exchange(String requestId, String os, String arch) {}

    public record Adopt(ManagedProtocol.Decimal expectedEpoch) {}

    public record Disconnect(ManagedProtocol.Decimal managerEpoch) {}

    @PostMapping("/disconnect")
    public Object disconnect(HttpServletRequest request, @RequestBody Disconnect body) {
        instances.disconnectManager(auth(request), decimal(body.managerEpoch));
        return ResponseEntity.noContent().build();
    }

    public record Rotation(
            String requestId,
            ManagedProtocol.Decimal expectedCredentialRevision,
            boolean revokePrevious) {}

    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
            using = CredentialRecoveryDeserializer.class)
    public record CredentialRecovery(
            String requestId, ManagedProtocol.Decimal expectedCredentialRevision) {}

    public static final class CredentialRecoveryDeserializer
            extends com.fasterxml.jackson.databind.JsonDeserializer<CredentialRecovery> {
        @Override
        public CredentialRecovery deserialize(
                com.fasterxml.jackson.core.JsonParser parser,
                com.fasterxml.jackson.databind.DeserializationContext context)
                throws java.io.IOException {
            com.fasterxml.jackson.databind.JsonNode node = parser.getCodec().readTree(parser);
            if (!node.isObject()
                    || node.size() != 2
                    || !node.path("requestId").isTextual()
                    || !node.path("expectedCredentialRevision").isTextual())
                throw new IllegalArgumentException("invalid credential recovery request");
            String requestId = node.get("requestId").textValue();
            RuntimeInstanceService.validRequestId(requestId);
            return new CredentialRecovery(
                    requestId,
                    ManagedProtocol.Decimal.of(
                            decimal(node.get("expectedCredentialRevision").textValue())));
        }
    }

    public record Phase(
            String requestId,
            String phase,
            ManagedProtocol.Decimal expectedVersion,
            ManagedProtocol.Decimal managerEpoch) {}

    public record Operation(
            String requestId,
            String operationType,
            String targetRelease,
            String targetDigest,
            String os,
            String arch,
            ManagedProtocol.Decimal managerEpoch, ManagedProtocol.Decimal targetExecutorId,
            ManagedProtocol.Decimal expectedGeneration, ManagedProtocol.Decimal expectedConfigVersion,
            String restartMode) {
        public Operation(String requestId,String operationType,String targetRelease,String targetDigest,String os,String arch,ManagedProtocol.Decimal managerEpoch) {
            this(requestId,operationType,targetRelease,targetDigest,os,arch,managerEpoch,null,null,null,null);
        }
    }

    public record Inventory(
            ManagedProtocol.Decimal managerEpoch,
            ManagedProtocol.Decimal observedRevision,
            String observedRelease,
            String lifecycleState,
            String resourceSummary, RuntimeReadinessVerifier.Readiness readiness) {
        public Inventory(ManagedProtocol.Decimal managerEpoch, ManagedProtocol.Decimal observedRevision,
                String observedRelease, String lifecycleState, String resourceSummary) {
            this(managerEpoch,observedRevision,observedRelease,lifecycleState,resourceSummary,null);
        }
    }

    public record Commit(
            String requestId,
            ManagedProtocol.Decimal managerEpoch,
            String targetDigest,
            String receiptId) {}

    public record StorageHandoff(RuntimeInstanceService.StorageHandoffProof proof,String previousWorkerCredential) { @Override public String toString(){return "StorageHandoff[REDACTED]";} }
    @PostMapping("/bindings/handoff")
    public Object storageHandoff(HttpServletRequest r, @RequestBody StorageHandoff body) {
        return instances.handoffBinding(auth(r),body.proof(),body.previousWorkerCredential());
    }

    @PostMapping("/register")
    public Object register(HttpServletRequest r, @RequestBody Exchange body) {
        return instances.exchange(auth(r), body.requestId, body.os, body.arch);
    }

    @GetMapping("/bootstrap")
    public Object bootstrap(HttpServletRequest r) {
        return instances.bootstrap(auth(r));
    }

    @GetMapping("/releases/{digest}")
    public Object repairManifest(HttpServletRequest r, @PathVariable String digest) {
        return operations.repairManifest(auth(r), digest);
    }

    @GetMapping("/desired")
    public Object desired(
            HttpServletRequest r,
            @RequestParam String revision,
            @RequestParam(required = false) String pageToken) {
        return instances.desiredSnapshot(auth(r), decimal(revision), pageToken);
    }

    @PostMapping("/adopt")
    public Object adopt(HttpServletRequest r, @RequestBody Adopt body) {
        return instances.adoptManager(auth(r), decimal(body.expectedEpoch));
    }

    @PostMapping("/credentials/rotate")
    public Object rotate(HttpServletRequest r, @RequestBody Rotation body) {
        return instances.rotateManager(
                auth(r),
                body.requestId,
                decimal(body.expectedCredentialRevision),
                body.revokePrevious);
    }

    @PostMapping("/credentials/prepare")
    public Object prepare(HttpServletRequest r, @RequestBody CredentialRecovery body) {
        return instances.prepareManager(
                auth(r), body.requestId, decimal(body.expectedCredentialRevision));
    }

    @PostMapping("/credentials/activate")
    public Object activate(HttpServletRequest r, @RequestBody CredentialRecovery body) {
        return instances.activateManager(
                auth(r), body.requestId, decimal(body.expectedCredentialRevision));
    }

    @GetMapping("/status")
    public Object status(HttpServletRequest r) {
        return instances.status(auth(r));
    }

    @GetMapping("/bindings/{id}/authorization")
    public Object authorization(HttpServletRequest r, @PathVariable String id) {
        String[] protocol=r.getParameterValues("nativeTransportProtocol");
        if(protocol==null) return instances.bindingAuthorization(auth(r),decimal(id));
        if(protocol.length!=1 || !"v1".equals(protocol[0]))
            throw new IllegalArgumentException("unsupported native transport protocol");
        return org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(r.getParameter("configRef") == null
                        ? instances.nativeBindingAuthorization(auth(r),decimal(id))
                        : instances.nativeBindingAuthorization(auth(r),decimal(id),singleConfigRef(r)));
    }

    private static String singleConfigRef(HttpServletRequest request) {
        var refs=request.getParameterValues("configRef");
        if(refs==null || refs.length!=1 || refs[0].length()>128) throw new IllegalArgumentException("invalid config reference");
        return refs[0];
    }

    @PostMapping("/inventory")
    public Object inventory(HttpServletRequest r, @RequestBody Inventory body) {
        return instances.reportInventory(
                auth(r),
                new RuntimeInstanceService.InventoryReport(
                        decimal(body.managerEpoch),
                        decimal(body.observedRevision),
                        body.observedRelease,
                        body.lifecycleState,
                        body.resourceSummary, body.readiness));
    }

    @PostMapping("/operations")
    public Object operation(HttpServletRequest r, @RequestBody Operation body) {
        return snapshot(
                operations.requestOperation(
                        auth(r),
                        new RuntimeInstanceOperationService.OperationRequest(
                                body.requestId,
                                body.operationType,
                                body.targetRelease,
                                body.targetDigest,
                                decimal(body.managerEpoch),body.targetExecutorId,body.expectedGeneration,body.expectedConfigVersion,body.restartMode),
                        body.os,
                        body.arch));
    }

    @PostMapping("/operations/phase")
    public Object phase(HttpServletRequest r, @RequestBody Phase body) {
        return snapshot(
                operations.advance(
                        auth(r),
                        body.requestId,
                        body.phase,
                        decimal(body.expectedVersion),
                        decimal(body.managerEpoch)));
    }

    @PostMapping("/operations/commit")
    public Object commit(HttpServletRequest r, @RequestBody Commit body) {
        return operations.confirmCommit(
                auth(r),
                new RuntimeInstanceOperationService.CommitReceipt(
                        body.requestId,
                        decimal(body.managerEpoch),
                        body.targetDigest,
                        body.receiptId));
    }

    @GetMapping("/operations/active")
    public Object activeOperation(HttpServletRequest r) {
        var op=operations.activeOperation(auth(r));
        // The Manager distinguishes absence from a malformed/empty JSON reply.
        return op==null?ResponseEntity.noContent().build():snapshot(op);
    }
    @PostMapping("/operations/commit-proof")
    public Object commitProof(HttpServletRequest r,@RequestBody RuntimeInstanceOperationService.CommitProof proof) {return operations.confirmProof(auth(r),proof);}
    @PostMapping("/operations/stop-proof")
    public Object stopProof(HttpServletRequest r,@RequestBody RuntimeInstanceOperationService.StopProof proof) {return operations.confirmStop(auth(r),proof);}
    @PostMapping("/operations/failure")
    public Object failure(HttpServletRequest r,@RequestBody RuntimeInstanceOperationService.FailureReceipt proof) {return operations.confirmFailure(auth(r),proof);}
    public record PrepareWorkers(String requestId,ManagedProtocol.Decimal managerEpoch,List<RuntimeInstanceOperationService.ClosedWorker> closedWorkers,List<RuntimeInstanceOperationService.UnstartedStopped> unstartedStopped,List<RuntimeInstanceOperationService.StoppedHandoff> stoppedHandoffs,ManagedProtocol.BootRecord actualBootRecord,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit sourceUnit,String previousTransitionRequestId,List<RuntimeWorkerLifecycleService.PendingOrigin> pendingOrigins,List<RuntimeWorkerLifecycleService.PendingResult> pendingResults,List<RuntimeWorkerLifecycleService.PendingConversationReceipt> pendingConversationReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<RuntimeWorkerLifecycleService.PendingTaskReceipt> pendingTaskReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionPublication> pendingCompletionPublications,List<RuntimeWorkerLifecycleService.PendingNativeUsage> pendingNativeUsages) {
        public PrepareWorkers(String requestId,ManagedProtocol.Decimal managerEpoch,List<RuntimeInstanceOperationService.ClosedWorker> closedWorkers,List<RuntimeInstanceOperationService.UnstartedStopped> unstartedStopped,List<RuntimeInstanceOperationService.StoppedHandoff> stoppedHandoffs,ManagedProtocol.BootRecord actualBootRecord,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit sourceUnit,String previousTransitionRequestId,List<RuntimeWorkerLifecycleService.PendingOrigin> pendingOrigins,List<RuntimeWorkerLifecycleService.PendingResult> pendingResults,List<RuntimeWorkerLifecycleService.PendingConversationReceipt> pendingConversationReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<RuntimeWorkerLifecycleService.PendingTaskReceipt> pendingTaskReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionPublication> pendingCompletionPublications) {
            this(requestId,managerEpoch,closedWorkers,unstartedStopped,stoppedHandoffs,actualBootRecord,sourceUnit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,pendingCompletionCheckpoints,pendingTaskReceipts,pendingCompletionPublications,null);
        }
        public PrepareWorkers(String requestId,ManagedProtocol.Decimal managerEpoch,List<RuntimeInstanceOperationService.ClosedWorker> closedWorkers,List<RuntimeInstanceOperationService.UnstartedStopped> absent,List<RuntimeInstanceOperationService.StoppedHandoff> handoffs,ManagedProtocol.BootRecord boot,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit unit,String previous,List<RuntimeWorkerLifecycleService.PendingOrigin> origins,List<RuntimeWorkerLifecycleService.PendingResult> results,List<RuntimeWorkerLifecycleService.PendingConversationReceipt> conversations) {
            this(requestId,managerEpoch,closedWorkers,absent,handoffs,boot,unit,previous,origins,results,conversations,null,null,null);
        }
        public PrepareWorkers(String requestId,ManagedProtocol.Decimal managerEpoch,List<RuntimeInstanceOperationService.ClosedWorker> closedWorkers,List<RuntimeInstanceOperationService.UnstartedStopped> absent,List<RuntimeInstanceOperationService.StoppedHandoff> handoffs) {
            this(requestId,managerEpoch,closedWorkers,absent,handoffs,null,null,null,null,null,null,null,null,null);
        }
    }
    @PostMapping("/operations/workers/prepare")
    public Object prepareWorkers(HttpServletRequest r,@RequestBody PrepareWorkers proof) {return operations.prepareWorkers(auth(r),proof.requestId(),decimal(proof.managerEpoch()),proof.closedWorkers(),proof.unstartedStopped(),proof.stoppedHandoffs(),proof.actualBootRecord(),proof.sourceUnit(),proof.previousTransitionRequestId(),proof.pendingOrigins(),proof.pendingResults(),proof.pendingConversationReceipts(),proof.pendingCompletionCheckpoints(),proof.pendingTaskReceipts(),proof.pendingCompletionPublications(),proof.pendingNativeUsages());}

    static Object snapshot(RuntimeInstanceOperationDO op) {
        return Map.of(
                "operationId",
                Long.toString(op.getId()),
                "runtimeInstanceId",
                Long.toString(op.getRuntimeInstanceId()),
                "operationType",
                op.getOperationType(),
                "requestId",
                op.getRequestId(),
                "phase",
                op.getPhase(),
                "opVersion",
                Long.toString(op.getOpVersion()),
                "targetRelease",
                op.getTargetRelease(),
                "targetDigest",
                op.getTargetDigest(),
                "frozenInventory",
                ManagedBindingConfiguration.managerFrozenInventory(op.getFrozenInventory()));
    }

    static InstanceAuth auth(HttpServletRequest request) {
        Object a = request.getAttribute(RuntimeMachineAuthFilter.PRINCIPAL);
        if (!(a instanceof InstanceAuth)) throw new SecurityException("machine identity required");
        return (InstanceAuth) a;
    }

    static long decimal(ManagedProtocol.Decimal value) {
        if (value == null) throw new IllegalArgumentException("decimal required");
        return value.value();
    }

    static long decimal(String value) {
        if (value == null || !value.matches("0|[1-9][0-9]{0,18}"))
            throw new IllegalArgumentException("invalid decimal");
        return Long.parseLong(value);
    }
}
