package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;

import com.aliyun.autowonder.dispatch.ExecutionOwnershipService;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Single-binding lifecycle under the existing instance operation journal. No business owner is retagged. */
@Service
public class RuntimeWorkerLifecycleService {
    public record Scope(Decimal targetExecutorId,Decimal expectedGeneration,Decimal expectedConfigVersion,
            String sourceDesiredState,String targetDesiredState,String restartMode) {}
    public record Preparation(String requestId,boolean prepared,Decimal workerGeneration,ControlFence controlFence) {}
    public record PendingOrigin(ExecutionFence fence,String resultOriginSha256) {}
    public record PendingResult(ExecutionFence fence,String resultOriginSha256,String resultId,String transportPayloadDigest) {}
    public record PendingConversationReceipt(String resultOriginSha256,String transportPayloadDigest) {}
    /** Immutable native call identity; the scope digest is produced from the Runtime's canonical source. */
    public record PendingNativeUsage(String resultOriginSha256,String sourceKey,String callId,
            String sessionId,String sourceScopeSha256) {}
    static List<PendingNativeUsage> retainNativeUsages(Map<String,PendingOrigin> origins, Scope scope,
            JsonNode previous, List<PendingNativeUsage> pending) {
        if (pending.size() > com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.MAX_NATIVE_USAGE_SCOPES)
            throw new SecurityException("native usage scope budget exceeded");
        var byOrigin = new HashMap<String, Set<PendingNativeUsage>>();
        var calls = new HashSet<String>();
        for (var item : pending) {
            com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.validateNativeUsageScope(item);
            if (!origins.containsKey(item.resultOriginSha256())
                    || !calls.add(item.resultOriginSha256()+":"+item.sourceKey()+":"+item.callId()))
                throw new SecurityException("unverified or duplicate native usage origin");
            byOrigin.computeIfAbsent(item.resultOriginSha256(), key -> new HashSet<>()).add(item);
        }
        var priorByOrigin = new HashMap<String, Set<PendingNativeUsage>>();
        if (previous != null && previous.has("retainedNativeUsages")) {
            var items = previous.path("retainedNativeUsages");
            if (!items.isArray() || items.size() > com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.MAX_NATIVE_USAGE_SCOPES)
                throw new SecurityException("invalid previous native usage scopes");
            var mapper = new ObjectMapper();
            for (var value : items) {
                var item = mapper.convertValue(value, PendingNativeUsage.class);
                com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.validateNativeUsageScope(item);
                if (!priorByOrigin.computeIfAbsent(item.resultOriginSha256(), key -> new HashSet<>()).add(item))
                    throw new SecurityException("duplicate previous native usage scope");
            }
        }
        for (var origin : origins.values()) {
            if (origin.fence().workerGeneration().equals(scope.expectedGeneration())) continue;
            if (!byOrigin.getOrDefault(origin.resultOriginSha256(), Set.of())
                    .equals(priorByOrigin.getOrDefault(origin.resultOriginSha256(), Set.of())))
                throw new SecurityException("continuous complete native usage scope unavailable");
        }
        return List.copyOf(pending);
    }
    public record PendingCompletionCheckpoint(String resultOriginSha256,String resultId,Decimal checkpointSeq,
            String archiveSha256,Decimal archiveSizeBytes,String provider,String providerSessionId,String runtimeId,String activeStepId) {
        public PendingCompletionCheckpoint {provider=Objects.toString(provider,"");providerSessionId=Objects.toString(providerSessionId,"");runtimeId=Objects.toString(runtimeId,"");activeStepId=Objects.toString(activeStepId,"");}
    }
    public record PendingTaskReceipt(String resultOriginSha256,String transportPayloadDigest) {}
    public record PendingCompletionPublication(String resultOriginSha256,String resultId,String path,String sha256,
            Decimal sizeBytes,String idempotencyKey,String metadataDigest) {}
    private com.aliyun.autowonder.dispatch.ManagedExecutionGrant resultProofs;
    @org.springframework.beans.factory.annotation.Autowired
    public void setResultProofs(com.aliyun.autowonder.dispatch.ManagedExecutionGrant value) {resultProofs=value;}
    private final RuntimeInstanceDao instances;
    private final ExecutorDao bindings;
    private final RuntimeInstanceOperationDao operations;
    private final RuntimeInstanceService control;
    private final RuntimeReleaseController releases;
    private final JdbcTemplate jdbc;
    private final ExecutorRegistry registry;
    private final PresenceManager presence;
    private final ObjectMapper json=new ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    public RuntimeWorkerLifecycleService(RuntimeInstanceDao instances,ExecutorDao bindings,RuntimeInstanceOperationDao operations,
            RuntimeInstanceService control,RuntimeReleaseController releases,JdbcTemplate jdbc,ExecutorRegistry registry,PresenceManager presence) {
        this.instances=instances;this.bindings=bindings;this.operations=operations;this.control=control;
        this.releases=releases;this.jdbc=jdbc;this.registry=registry;this.presence=presence;
    }
    public static boolean isWorkerOperation(String kind) { return "RESTART".equals(kind)||"RECOVER".equals(kind); }
    public boolean available() { try {control.enabled();return true;} catch(ManagedCompatibilityGate.Unavailable disabled) {return false;} }
    public boolean available(ExecutorDO binding) {
        if(!available() || binding==null || QcaBindingService.retirementBlocked(jdbc,binding))return false;
        var row=instances.findById(binding.getTenantId(),binding.getRuntimeInstanceId());
        return row!=null && ManagedWorkerObservation.started(row,binding);
    }
    public RuntimeReleaseController.SignedManifest current(RuntimeInstanceDO row) {
        if(row.getCommitRevision()==null || row.getCommitRevision()<=0) throw new IllegalStateException("accepted runtime release required");
        var committed=operations.findLatestCommittedUpgrade(row.getTenantId(),row.getId());
        if(committed==null || committed.getReceipt()==null) throw new IllegalStateException("accepted runtime release required");
        try {
            var proof=json.readTree(committed.getReceipt()).path("receipt");var boot=proof.path("actualBootRecord");
            if(!Long.toString(row.getCommitRevision()).equals(boot.path("revision").asText())
                    || !committed.getTargetDigest().equals(boot.path("active").asText())) throw new IllegalStateException();
            var manifest=json.treeToValue(json.readTree(committed.getFrozenInventory()).path("manifest"),RuntimeReleaseController.SignedManifest.class);
            return releases.validateRepairManifest(manifest,committed.getTargetRelease(),committed.getTargetDigest(),manifest.os(),manifest.arch());
        } catch(Exception invalid) {throw new IllegalStateException("accepted runtime release unavailable");}
    }
    public RuntimeReleaseController.SignedManifest current(ExecutorDO binding) {
        actorAuth(binding);control.enabled();var row=instances.findById(binding.getTenantId(),binding.getRuntimeInstanceId());
        if(row==null)throw new SecurityException("runtime instance unavailable");return current(row);
    }
    public RuntimeReleaseController.SignedManifest selected(ExecutorDO binding,boolean update,String requestedRelease) {
        actorAuth(binding);control.enabled();var row=instances.findById(binding.getTenantId(),binding.getRuntimeInstanceId());
        if(row==null) throw new SecurityException("runtime instance unavailable");
        var current=current(row);
        control.requireCanonicalWorkspaceRoot(row,binding,ExecutorLaunchConfigService.parse(binding.getLaunchConfig()).workspaceRoot);
        return requestedRelease!=null?releases.byRelease(requestedRelease,current.os(),current.arch()):
                update?releases.recommended(current.os(),current.arch()):current;
    }
    @Transactional
    public RuntimeInstanceOperationDO restart(ExecutorDO binding,Integer expectedVersion,String mode,String requestId) {
        var auth=actorAuth(binding);var row=control.require(auth,true);var current=current(row);
        int version=expectedVersion==null?binding.getConfigVersion():expectedVersion;
        if(row.getActiveOperationId()!=null) {
            var active=operations.findById(auth.tenantId(),auth.instanceId(),row.getActiveOperationId());
            if(active!=null && "RESTART".equals(active.getOperationType())) {
                var scope=scope(active);
                if(scope.targetExecutorId().value()==binding.getId() && scope.expectedConfigVersion().value()==version
                        && Objects.equals(scope.restartMode(),Objects.toString(mode,""))) return active;
            }
            throw new IllegalStateException("runtime operation active");
        }
        return request(auth,new RuntimeInstanceOperationService.OperationRequest(requestId,"RESTART",current.releaseKey(),current.digest(),
                row.getManagerEpoch(),Decimal.of(binding.getId()),Decimal.of(binding.getWorkerGeneration()),Decimal.of(version),Objects.toString(mode,"")),true);
    }
    private InstanceAuth actorAuth(ExecutorDO binding) {
        if(binding==null || !"managed".equals(binding.getManagementMode()) || binding.getRuntimeInstanceId()==null)
            throw new SecurityException("managed binding required");
        var row=instances.findById(binding.getTenantId(),binding.getRuntimeInstanceId());
        if(row==null || !Long.toString(binding.getTenantId()).equals(row.getWorkspaceAuthorization()))
            throw new SecurityException("runtime workspace unavailable");
        return new InstanceAuth(binding.getTenantId(),binding.getRuntimeInstanceId(),binding.getTenantId(),RuntimeCredentialService.Scope.MANAGER);
    }
    @Transactional
    public RuntimeInstanceOperationDO request(InstanceAuth auth,RuntimeInstanceOperationService.OperationRequest request,boolean actorRestart) {
        RuntimeInstanceService.requireScope(auth,RuntimeCredentialService.Scope.MANAGER);var row=control.require(auth,true);
        if(!isWorkerOperation(request.operationType()))
            throw new SecurityException("actor restart intent required");
        if(request.expectedManagerEpoch()==null || request.expectedManagerEpoch()!=row.getManagerEpoch().longValue())
            throw new IllegalStateException("stale lifecycle epoch");
        var old=operations.findByRequest(auth.tenantId(),auth.instanceId(),request.requestId());
        if(old!=null) {
            var frozen=scope(old);
            if(!Objects.equals(old.getOperationType(),request.operationType()) || !Objects.equals(old.getTargetRelease(),request.targetRelease())
                    || !Objects.equals(old.getTargetDigest(),request.targetDigest()) || !frozen.targetExecutorId().equals(request.targetExecutorId())
                    || !frozen.expectedGeneration().equals(request.expectedGeneration()) || !frozen.expectedConfigVersion().equals(request.expectedConfigVersion())
                    || !frozen.restartMode().equals(request.restartMode())) throw new IllegalStateException("lifecycle request replay conflict");
            return old;
        }
        if("RESTART".equals(request.operationType())&&!actorRestart) throw new SecurityException("actor restart intent required");
        if(row.getActiveOperationId()!=null) throw new IllegalStateException("runtime operation active");
        var manifest=current(row);
        if(!manifest.releaseKey().equals(request.targetRelease()) || !manifest.digest().equals(request.targetDigest()))
            throw new SecurityException("Worker transition must preserve accepted release");
        var binding=lockBinding(auth,request.targetExecutorId().value());
        QcaBindingService.requireActiveForUpdate(jdbc,binding);
        if(!Objects.equals(binding.getWorkerGeneration(),request.expectedGeneration().value())
                || binding.getConfigVersion()==null || binding.getConfigVersion().longValue()!=request.expectedConfigVersion().value()
                || !Set.of("READY","NO_NEW_ASSIGNMENTS","STOPPED").contains(binding.getDesiredState())
                || "RECOVER".equals(request.operationType()) && "STOPPED".equals(binding.getDesiredState()))
            throw new IllegalStateException("Worker transition source changed");
        if(actorRestart && !ManagedWorkerObservation.started(row,binding)) throw new IllegalStateException("managed Worker has no trusted started source");
        if(actorRestart)control.requireCanonicalWorkspaceRoot(row,binding,ExecutorLaunchConfigService.parse(binding.getLaunchConfig()).workspaceRoot);
        ManagedBindingConfiguration.of(binding); // Exact protected configuration must be available before creating intent.
        String target="STOPPED".equals(binding.getDesiredState())?stoppedDisposition(row,binding):binding.getDesiredState();
        var frozenScope=new Scope(request.targetExecutorId(),request.expectedGeneration(),request.expectedConfigVersion(),
                ManagedBindingConfiguration.managerState(binding.getDesiredState()),ManagedBindingConfiguration.managerState(target),request.restartMode());
        var spec=new BindingSpec(Decimal.of(binding.getId()),Decimal.of(binding.getAgentId()),Decimal.of(binding.getConfigVersion()),binding.getProviderId(),
                ManagedBindingConfiguration.managerState(target),manifest.releaseKey(),"binding:"+binding.getId()+":"+binding.getConfigVersion());
        var deployment=new LinkedHashMap<String,Object>();deployment.put("executorId",Long.toString(binding.getId()));deployment.put("workerGeneration",Long.toString(binding.getWorkerGeneration()));
        deployment.put("configVersion",Integer.toString(binding.getConfigVersion()));deployment.put("providerId",binding.getProviderId());deployment.put("providerIdentity",ProviderBindingPolicy.identity(binding));
        deployment.put("desiredState",spec.desiredState());deployment.put("launchConfig",binding.getLaunchConfig());
        var op=new RuntimeInstanceOperationDO();op.setTenantId(auth.tenantId());op.setRuntimeInstanceId(auth.instanceId());op.setRequestId(request.requestId());
        op.setOperationType(request.operationType());op.setTargetRelease(manifest.releaseKey());op.setTargetDigest(manifest.digest());op.setPhase("REQUESTED");op.setOpVersion(0L);
        op.setFrozenInventory(encode(Map.of("manifest",manifest,"snapshotRevision",Long.toString(row.getDesiredRevision()),"bindings",List.of(spec),
                "deployments",List.of(deployment),"previousRelease",Objects.toString(row.getObservedRelease(),""),"workerTransition",frozenScope)));
        operations.insert(op);
        if(instances.compareAndSetActiveOperation(auth.tenantId(),auth.instanceId(),row.getManagerEpoch(),null,op.getId())!=1)
            throw new IllegalStateException("Worker operation acquisition changed");
        row.setAdmissionState("CLOSED");control.save(row);return op;
    }
    private String stoppedDisposition(RuntimeInstanceDO row,ExecutorDO binding) {
        var stop=operations.findLatestCommittedStop(row.getTenantId(),row.getId());var upgrade=operations.findLatestCommittedUpgrade(row.getTenantId(),row.getId());
        if(stop==null && !ManagedStopDisposition.frozenStopped(upgrade,binding.getId()))return "READY"; // Existing explicitly stopped source, not unknown stopped upgrade history.
        return "NO_NEW_ASSIGNMENTS".equals(ManagedStopDisposition.current(row,binding.getId(),binding.getWorkerGeneration(),stop,upgrade).desiredState())?"NO_NEW_ASSIGNMENTS":"READY";
    }
    @Transactional
    public Preparation prepare(InstanceAuth auth,String requestId,long epoch,List<RuntimeInstanceOperationService.ClosedWorker> sources,
            BootRecord boot,ExecutionOwnershipService.WorkerUnit unit,String previousTransitionRequestId,List<PendingOrigin> pendingOrigins,List<PendingResult> pendingResults) {
        return prepare(auth,requestId,epoch,sources,boot,unit,previousTransitionRequestId,pendingOrigins,pendingResults,List.of());
    }
    @Transactional
    public Preparation prepare(InstanceAuth auth,String requestId,long epoch,List<RuntimeInstanceOperationService.ClosedWorker> sources,
            BootRecord boot,ExecutionOwnershipService.WorkerUnit unit,String previousTransitionRequestId,List<PendingOrigin> pendingOrigins,List<PendingResult> pendingResults,List<PendingConversationReceipt> pendingConversationReceipts) {
        return prepare(auth,requestId,epoch,sources,boot,unit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,List.of(),List.of());
    }
    @Transactional
    public Preparation prepare(InstanceAuth auth,String requestId,long epoch,List<RuntimeInstanceOperationService.ClosedWorker> sources,
            BootRecord boot,ExecutionOwnershipService.WorkerUnit unit,String previousTransitionRequestId,List<PendingOrigin> pendingOrigins,List<PendingResult> pendingResults,List<PendingConversationReceipt> pendingConversationReceipts,List<PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<PendingTaskReceipt> pendingTaskReceipts) {
        return prepare(auth,requestId,epoch,sources,boot,unit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,pendingCompletionCheckpoints,pendingTaskReceipts,List.of());
    }
    @Transactional
    public Preparation prepare(InstanceAuth auth,String requestId,long epoch,List<RuntimeInstanceOperationService.ClosedWorker> sources,
            BootRecord boot,ExecutionOwnershipService.WorkerUnit unit,String previousTransitionRequestId,List<PendingOrigin> pendingOrigins,List<PendingResult> pendingResults,List<PendingConversationReceipt> pendingConversationReceipts,List<PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<PendingTaskReceipt> pendingTaskReceipts,List<PendingCompletionPublication> pendingCompletionPublications) {
        return prepare(auth,requestId,epoch,sources,boot,unit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,pendingCompletionCheckpoints,pendingTaskReceipts,pendingCompletionPublications,List.of());
    }
    @Transactional
    public Preparation prepare(InstanceAuth auth,String requestId,long epoch,List<RuntimeInstanceOperationService.ClosedWorker> sources,
            BootRecord boot,ExecutionOwnershipService.WorkerUnit unit,String previousTransitionRequestId,List<PendingOrigin> pendingOrigins,List<PendingResult> pendingResults,List<PendingConversationReceipt> pendingConversationReceipts,List<PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<PendingTaskReceipt> pendingTaskReceipts,List<PendingCompletionPublication> pendingCompletionPublications,List<PendingNativeUsage> pendingNativeUsages) {
        RuntimeInstanceService.requireScope(auth,RuntimeCredentialService.Scope.MANAGER);var row=control.require(auth,true);
        var op=operation(auth,requestId);var frozen=scope(op);
        if(epoch!=row.getManagerEpoch()) throw new IllegalStateException("stale lifecycle epoch");
        if(sources==null || sources.size()!=1) throw new IllegalArgumentException("one closed target required");
        var incoming=json.valueToTree(Map.of("workerPreparation",sources,"sourceBootRecord",Objects.requireNonNull(boot),"sourceUnit",Objects.requireNonNull(unit)));
        if(previousTransitionRequestId!=null) {
            RuntimeInstanceService.validRequestId(previousTransitionRequestId);
            ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).put("previousTransitionRequestId",previousTransitionRequestId);
        }
        pendingOrigins=pendingOrigins==null?List.of():List.copyOf(pendingOrigins);
        pendingResults=pendingResults==null?List.of():List.copyOf(pendingResults);
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("pendingOrigins",json.valueToTree(pendingOrigins));
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("pendingResults",json.valueToTree(pendingResults));
        pendingConversationReceipts=pendingConversationReceipts==null?List.of():List.copyOf(pendingConversationReceipts);
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("pendingConversationReceipts",json.valueToTree(pendingConversationReceipts));
        pendingCompletionCheckpoints=pendingCompletionCheckpoints==null?List.of():List.copyOf(pendingCompletionCheckpoints);
        pendingTaskReceipts=pendingTaskReceipts==null?List.of():List.copyOf(pendingTaskReceipts);
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("pendingCompletionCheckpoints",json.valueToTree(pendingCompletionCheckpoints));
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("pendingTaskReceipts",json.valueToTree(pendingTaskReceipts));
        pendingCompletionPublications=pendingCompletionPublications==null?List.of():List.copyOf(pendingCompletionPublications);
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("pendingCompletionPublications",json.valueToTree(pendingCompletionPublications));
        pendingNativeUsages=pendingNativeUsages==null?List.of():List.copyOf(pendingNativeUsages);
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("pendingNativeUsages",json.valueToTree(pendingNativeUsages));
        var binding=lockBinding(auth,frozen.targetExecutorId().value());
        if(op.getReceipt()!=null) {
            try {
                var stored=json.readTree(op.getReceipt());
                if(stored.has("workerPreparation")) {
                    var previous=stored.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)previous).remove(List.of("ack","completion","retainedOrigins","retainedResults","retainedConversationReceipts","retainedCompletionCheckpoints","retainedTaskReceipts","retainedCompletionPublications","retainedNativeUsages"));
                    if(!previous.has("pendingNativeUsages") && pendingNativeUsages.isEmpty())((com.fasterxml.jackson.databind.node.ObjectNode)previous).putArray("pendingNativeUsages");
                    if(!previous.has("pendingCompletionPublications") && pendingCompletionPublications.isEmpty())((com.fasterxml.jackson.databind.node.ObjectNode)previous).putArray("pendingCompletionPublications");
                    if(!previous.has("pendingCompletionCheckpoints") && pendingCompletionCheckpoints.isEmpty())((com.fasterxml.jackson.databind.node.ObjectNode)previous).putArray("pendingCompletionCheckpoints");
                    if(!previous.has("pendingTaskReceipts") && pendingTaskReceipts.isEmpty())((com.fasterxml.jackson.databind.node.ObjectNode)previous).putArray("pendingTaskReceipts");
                    if(!previous.equals(incoming) || binding.getWorkerGeneration()!=Math.addExact(frozen.expectedGeneration().value(),1)
                            || binding.getConfigVersion().longValue()!=frozen.expectedConfigVersion().value()
                            || !binding.getDesiredState().equals(storedState(frozen.targetDesiredState())))
                        throw new IllegalStateException("Worker preparation replay conflict");
                    return new Preparation(requestId,true,Decimal.of(binding.getWorkerGeneration()),fence(row));
                }
            } catch(java.io.IOException invalid) {throw new IllegalStateException("Worker preparation unavailable");}
        }
        if(!Objects.equals(row.getActiveOperationId(),op.getId()) || !Set.of("DRAINING","SWITCHING","VERIFYING").contains(op.getPhase()))
            throw new IllegalStateException("Worker transition is not drained");
        verifyBoot(row,op,boot);
        var source=sources.get(0);verifyClosed(row,auth,frozen,source,unit);
        JsonNode previousReceipt=null;
        if(previousTransitionRequestId!=null) {
            var previous=operations.findByRequest(auth.tenantId(),auth.instanceId(),previousTransitionRequestId);
            var transition=com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.transition(previous,frozen.targetExecutorId().value());
            if(transition==null || transition.candidate().generation().value()!=frozen.expectedGeneration().value()
                    || !transition.candidate().processBirthId().equals(source.source().processBirthId())
                    || !transition.candidate().canonicalDataRoot().equals(source.source().canonicalDataRoot())
                    || !transition.candidate().storageRevision().equals(source.source().storageRevision()))
                throw new SecurityException("Worker predecessor proof unavailable");
            previousReceipt=transition.receipt();
        }
        retainPending(row,auth,frozen,source.source(),incoming,previousReceipt,pendingOrigins,pendingResults,pendingConversationReceipts,pendingCompletionCheckpoints,pendingTaskReceipts,pendingCompletionPublications,pendingNativeUsages);
        if(binding.getWorkerGeneration()!=frozen.expectedGeneration().value() || binding.getConfigVersion().longValue()!=frozen.expectedConfigVersion().value()
                || !ManagedBindingConfiguration.managerState(binding.getDesiredState()).equals(frozen.sourceDesiredState()))
            throw new IllegalStateException("Worker transition source changed");
        long generation=Math.addExact(frozen.expectedGeneration().value(),1);long before=row.getDesiredRevision();
        String target=storedState(frozen.targetDesiredState());
        if(jdbc.update("UPDATE executor SET worker_generation=?,desired_state=?,observed_config_version=NULL WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND management_mode='managed' AND worker_generation=? AND config_version=? AND desired_state=? AND is_deleted=0",generation,target,auth.tenantId(),auth.instanceId(),binding.getId(),frozen.expectedGeneration().value(),frozen.expectedConfigVersion().value(),binding.getDesiredState())!=1)
            throw new IllegalStateException("Worker generation changed");
        row.setDesiredRevision(Math.addExact(before,1));row.setAdmissionState("CLOSED");
        if("STOPPED".equals(row.getLifecycleState())) row.setLifecycleState("RECOVERING");
        control.save(row,before);
        var ack=new Preparation(requestId,true,Decimal.of(generation),fence(row));
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("ack",json.valueToTree(ack));op.setReceipt(encode(incoming));
        if(operations.updatePhase(op,op.getOpVersion(),op.getPhase())!=1) throw new IllegalStateException("Worker preparation changed");
        return ack;
    }
    @Transactional
    public RuntimeInstanceOperationService.ProofAck complete(InstanceAuth auth,RuntimeInstanceOperationService.CommitProof proof) {
        RuntimeInstanceService.requireScope(auth,RuntimeCredentialService.Scope.MANAGER);var row=control.require(auth,true);var op=operation(auth,proof.requestId());
        if(proof.managerEpoch()==null || proof.managerEpoch().value()!=row.getManagerEpoch()) throw new IllegalStateException("stale lifecycle epoch");
        var frozen=scope(op);var binding=lockBinding(auth,frozen.targetExecutorId().value());var receipt=proof.receipt();
        if("COMMITTED".equals(op.getPhase())) {
            try {if(!json.readTree(op.getReceipt()).path("completion").equals(json.valueToTree(receipt))) throw new IllegalStateException("Worker completion replay conflict");}
            catch(java.io.IOException invalid) {throw new IllegalStateException("Worker completion unavailable");}
            if(binding.getWorkerGeneration()!=Math.addExact(frozen.expectedGeneration().value(),1))throw new IllegalStateException("Worker generation advanced");
            return proofAck(row,op);
        }
        if(!Objects.equals(row.getActiveOperationId(),op.getId()) || !"VERIFYING".equals(op.getPhase()) || receipt==null || !proof.requestId().equals(receipt.txId())
                || !op.getTargetDigest().equals(receipt.targetDigest()) || receipt.commitRevision().value()!=row.getCommitRevision()
                || receipt.workers()==null || receipt.workers().size()!=1 || receipt.appliedWorkers().size()!=1 || !receipt.frozenInventory().isEmpty()
                || !receipt.unstartedStopped().isEmpty() || !receipt.stoppedHandoffs().isEmpty()) throw new IllegalStateException("complete target replacement required");
        var stored=tree(op.getReceipt());
        if(!stored.path("workerPreparation").equals(json.valueToTree(receipt.closedWorkers()))
                || !stored.path("sourceBootRecord").equals(json.valueToTree(receipt.sourceBootRecord()))
                || !stored.path("sourceBootRecord").equals(json.valueToTree(receipt.actualBootRecord()))) throw new IllegalStateException("Worker source evidence changed");
        verifyBoot(row,op,receipt.actualBootRecord());
        var source=receipt.closedWorkers().get(0).source();var candidate=receipt.workers().get(0);var applied=receipt.appliedWorkers().get(0);
        ManagedProtocol.managed("workerSnapshot/v1",candidate);
        String expectedRoot = source.canonicalDataRoot();
        if ("RESTART".equals(op.getOperationType())) {
            var deployment = tree(op.getFrozenInventory()).path("deployments").path(0);
            if (!Long.toString(binding.getId()).equals(deployment.path("executorId").asText())
                    || !Long.toString(frozen.expectedConfigVersion().value()).equals(deployment.path("configVersion").asText()))
                throw new SecurityException("frozen Worker configuration unavailable");
            String target = ExecutorLaunchConfigService.parse(deployment.path("launchConfig").asText(null)).workspaceRoot;
            if (target != null && !target.isBlank()) {
                if (!ManagedWorkerObservation.validWorkspaceTarget(expectedRoot, target))
                    throw new SecurityException("invalid frozen Worker workspace");
                expectedRoot = target;
            }
        }
        if(!candidate.equals(applied.snapshot()) || !candidate.executorId().equals(frozen.targetExecutorId())
                || candidate.generation().value()!=Math.addExact(frozen.expectedGeneration().value(),1)
                || binding.getWorkerGeneration()!=candidate.generation().value() || candidate.processBirthId().equals(source.processBirthId())
                || !candidate.unitId().equals(unitName(row,binding.getId(),candidate.generation().value()))
                || !candidate.canonicalDataRoot().equals(expectedRoot) || !candidate.storageRevision().equals(source.storageRevision())
                || !candidate.proxyScope().equals(row.getInstallationId()) || !candidate.executions().isEmpty()) throw new SecurityException("replacement identity mismatch");
        requireReplacementConfiguration(binding,frozen.expectedConfigVersion(),applied);
        var ws=registry.currentDispatchSnapshot(binding.getId()).orElseThrow(()->new IllegalStateException("replacement socket unavailable"));
        if(!presence.isExecutorOnline(binding.getId()) || !presence.isCurrentSession(binding.getId(),ws.sessionId())
                || !Objects.equals(ws.workerGeneration(),binding.getWorkerGeneration()) || !ws.authoritativeInventory() || !ws.inventoryReady()
                || ws.inventoryError()!=null || System.currentTimeMillis()-ws.reportedAt()>60000 || ws.reportedAt()>System.currentTimeMillis()+5000)
            throw new IllegalStateException("replacement inventory unavailable");
        ((com.fasterxml.jackson.databind.node.ObjectNode)stored).set("completion",json.valueToTree(receipt));
        op.setReceipt(encode(stored));op.setPhase("COMMITTED");op.setFinishedAt(new Date());
        if(operations.updatePhase(op,op.getOpVersion(),"VERIFYING")!=1) throw new IllegalStateException("Worker completion changed");
        row.setAdmissionState("CLOSED");
        if("RESTART".equals(op.getOperationType()) && "STOPPED".equals(frozen.sourceDesiredState()) && Set.of("RUNNING","NO_NEW_ASSIGNMENTS").contains(frozen.targetDesiredState()))
            ManagedWorkerObservation.resumedStop(row,op.getRequestId());
        control.save(row);
        if(instances.compareAndSetActiveOperation(auth.tenantId(),auth.instanceId(),row.getManagerEpoch(),op.getId(),null)!=1)
            throw new IllegalStateException("Worker operation release changed");
        return proofAck(row,op);
    }
    @Transactional
    public RuntimeInstanceOperationService.CommitAck failure(InstanceAuth auth,RuntimeInstanceOperationService.FailureReceipt failure) {
        RuntimeInstanceService.requireScope(auth,RuntimeCredentialService.Scope.MANAGER);
        var row=control.require(auth,true);var op=operation(auth,failure.requestId());
        if(failure.managerEpoch().value()!=row.getManagerEpoch() || !Objects.equals(row.getActiveOperationId(),op.getId())
                || !Set.of("REQUESTED","STAGING","WAITING_FOR_IDLE").contains(op.getPhase()) || op.getReceipt()!=null
                || !failure.closedWorkers().isEmpty() || !"FAILED".equals(failure.outcome())) throw new IllegalStateException("unknown target closure remains blocked");
        verifyBoot(row,op,failure.actualBootRecord());
        var target=lockBinding(auth,scope(op).targetExecutorId().value());
        if(target.getWorkerGeneration()!=scope(op).expectedGeneration().value() || target.getConfigVersion().longValue()!=scope(op).expectedConfigVersion().value())throw new IllegalStateException("Worker failure source changed");
        String previous=op.getPhase();op.setPhase("FAILED");op.setReceipt(encode(failure));op.setFinishedAt(new Date());
        if(operations.updatePhase(op,op.getOpVersion(),previous)!=1)throw new IllegalStateException("Worker failure changed");
        if(instances.compareAndSetActiveOperation(auth.tenantId(),auth.instanceId(),row.getManagerEpoch(),op.getId(),null)!=1)throw new IllegalStateException("Worker failure release changed");
        return new RuntimeInstanceOperationService.CommitAck(op.getRequestId(),op.getRequestId(),"FAILED");
    }
    public RuntimeInstanceOperationDO find(long tenant,long instance,String request,long executor) {
        var op=operations.findByRequest(tenant,instance,request);
        if(op==null || isWorkerOperation(op.getOperationType())&&scope(op).targetExecutorId().value()!=executor)
            throw new SecurityException("Worker operation unavailable");
        return op;
    }
    /** The target may commit before the next verified instance inventory reopens admission. */
    @Transactional(readOnly=true)
    public boolean bindingRestartReady(RuntimeInstanceOperationDO op) {
        if (!"COMMITTED".equals(op.getPhase()) || !"RESTART".equals(op.getOperationType())) return false;
        var target = scope(op);
        var instance = instances.findById(op.getTenantId(),op.getRuntimeInstanceId());
        var binding = bindings.findManagedById(op.getTenantId(),target.targetExecutorId().value());
        return observedRestartTarget(target,instance,binding);
    }
    static boolean observedRestartTarget(Scope target,RuntimeInstanceDO instance,ExecutorDO binding) {
        return instance != null && binding != null && Objects.equals(instance.getTenantId(),binding.getTenantId())
                && Objects.equals(instance.getId(),binding.getRuntimeInstanceId())
                && Objects.equals(binding.getId(),target.targetExecutorId().value()) && "managed".equals(binding.getManagementMode())
                && binding.getWorkerGeneration()!=null && binding.getWorkerGeneration()>target.expectedGeneration().value()
                && binding.getConfigVersion()!=null && binding.getConfigVersion().longValue()>=target.expectedConfigVersion().value()
                && Objects.equals(binding.getObservedConfigVersion(),binding.getConfigVersion().longValue())
                && "OPEN".equals(instance.getAdmissionState()) && "READY".equals(instance.getLifecycleState());
    }

    private void verifyClosed(RuntimeInstanceDO row,InstanceAuth auth,Scope frozen,RuntimeInstanceOperationService.ClosedWorker closed,ExecutionOwnershipService.WorkerUnit unit) {
        var source=closed.source();ManagedProtocol.managed("workerSnapshot/v1",source);
        String os=current(row).os();
        boolean validRoot="windows".equals(os)?RuntimeReadinessVerifier.windowsPath(source.canonicalDataRoot()):normalized(source.canonicalDataRoot());
        if(!ManagedWorkerObservation.sourceCompatible(row,source) || !source.executorId().equals(frozen.targetExecutorId()) || !source.generation().equals(frozen.expectedGeneration())
                || !unitName(row,source.executorId().value(),source.generation().value()).equals(source.unitId())
                || !source.proxyScope().equals(row.getInstallationId()) || !validRoot
                || !closed.unitInactive() || !closed.nativeProducersClosed() || !closed.usageTransferred()
                || !source.unitId().equals(unit.unitId()) || !source.processBirthId().equals(unit.processBirthId())
                || !text(unit.invocationId()) || !text(unit.bootId()) || !normalized(unit.cgroup())
                || !sourceContainment(os,unit)
                || new HashSet<>(unit.childBirthIds()).size()!=unit.childBirthIds().size()
                || unit.childBirthIds().stream().anyMatch(v->!text(v))) throw new SecurityException("complete original Worker closure required");
        for(String table:List.of("dispatch","agent_conversation_turn")) {
            String owner=table.equals("dispatch")?"executor_id":"owner_executor_id";
            var unclosed=jdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=? AND "+owner+"=? AND owner_worker_generation=? AND execution_epoch>0 AND (execution_authority IS NULL OR COALESCE(JSON_TYPE(JSON_EXTRACT(execution_authority,'$.stopReceipt')),'NULL')<>'OBJECT' OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.fence.executionEpoch')),'')<>CAST(execution_epoch AS CHAR) OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.fence.workerGeneration')),'')<>CAST(owner_worker_generation AS CHAR) OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.unit.unitId')),'')<>? OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.unit.invocationId')),'')<>? OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.unit.bootId')),'')<>? OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.unit.processBirthId')),'')<>?) LIMIT 1 FOR UPDATE",auth.tenantId(),source.executorId().value(),source.generation().value(),unit.unitId(),unit.invocationId(),unit.bootId(),unit.processBirthId());
            if(!unclosed.isEmpty())throw new IllegalStateException("original execution stop not accepted");
        }
    }
    static boolean sourceContainment(String os,ExecutionOwnershipService.WorkerUnit unit) {
        // The accepted signed release selects the OS; an incoming path cannot select its own rules.
        return switch(os) {
            case "linux" -> unit.cgroup().endsWith("/"+unit.unitId()) || unit.cgroup().contains("/"+unit.unitId()+"/");
            case "darwin" -> {
                if(!unit.cgroup().matches("/darwin/coalition/[1-9][0-9]*") || !unit.invocationId().equals(unit.processBirthId())) yield false;
                try {
                    Long.parseUnsignedLong(unit.cgroup().substring("/darwin/coalition/".length()));
                    yield true;
                } catch(NumberFormatException invalid) {yield false;}
            }
            case "windows" -> unit.cgroup().equals("/windows/"+unit.unitId())
                    && unit.invocationId().matches("[a-f0-9]{16}") && unit.processBirthId().matches("[a-f0-9]{16}")
                    && unit.bootId().matches("[a-f0-9]{32}");
            default -> false;
        };
    }
    private void retainPending(RuntimeInstanceDO row,InstanceAuth auth,Scope frozen,WorkerSnapshot source,JsonNode incoming,JsonNode previous,
            List<PendingOrigin> pendingOrigins,List<PendingResult> pendingResults,List<PendingConversationReceipt> pendingConversationReceipts,List<PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<PendingTaskReceipt> pendingTaskReceipts,List<PendingCompletionPublication> pendingCompletionPublications,List<PendingNativeUsage> pendingNativeUsages) {
        var wanted=new LinkedHashMap<String,PendingOrigin>();
        for(var item:pendingOrigins)addPending(wanted,item);
        for(var item:pendingResults) {
            if(item==null || !com.aliyun.autowonder.dispatch.DispatchResultCoordinator.validResultId(item.resultId())
                    || item.transportPayloadDigest()==null || !item.transportPayloadDigest().matches("[a-f0-9]{64}"))throw new SecurityException("invalid pending result identity");
            addPending(wanted,new PendingOrigin(item.fence(),item.resultOriginSha256()));
        }
        var origins=new ArrayList<JsonNode>();var results=new ArrayList<JsonNode>();
        for(var item:wanted.values()) {
            var original=item.fence();
            if(original.executorId().value()!=frozen.targetExecutorId().value())throw new SecurityException("foreign pending origin");
            JsonNode retained=null;
            if(original.workerGeneration().equals(frozen.expectedGeneration())) {
                if(resultProofs==null || source.executions().stream().noneMatch(original::equals))throw new SecurityException("pending source origin unavailable");
                String table=original.dispatchId()!=null?"dispatch":"agent_conversation_turn";String owner=original.dispatchId()!=null?"executor_id":"owner_executor_id";
                long id=(original.dispatchId()!=null?original.dispatchId():original.conversationTurnId()).value();
                var rows=jdbc.queryForList("SELECT execution_authority FROM "+table+" WHERE tenant_id=? AND id=? AND "+owner+"=? AND owner_worker_generation=? AND execution_epoch=?",auth.tenantId(),id,original.executorId().value(),original.workerGeneration().value(),original.executionEpoch().value());
                if(rows.size()!=1)throw new SecurityException("original pending owner unavailable");
                var authority=tree(Objects.toString(rows.getFirst().get("execution_authority"),null));String capsule=authority.path("resultOriginCapsule").asText();
                var origin=resultProofs.verifyResultOrigin(capsule);var stop=authority.path("stopReceipt");
                if(!origin.fence().equals(original) || !com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.sha(capsule).equals(item.resultOriginSha256())
                        || !origin.instanceRef().equals(new InstanceRef(row.getInstallationId(),Decimal.of(auth.instanceId()),Decimal.of(auth.tenantId()),Decimal.of(auth.workspaceId())))
                        || !stop.path("fence").equals(json.valueToTree(original)) || !stop.path("scope").equals(json.valueToTree(origin.executionScope()))
                        || !"CONFIRMED_STOPPED".equals(stop.path("state").asText()) || !stop.path("registrationsClosed").asBoolean()
                        || !stop.path("streamsDrained").asBoolean() || !stop.path("operationsStopped").asBoolean())throw new SecurityException("original pending stop unavailable");
                try {
                    var typed=json.treeToValue(stop,ExecutionOwnershipService.StopReceipt.class);
                    retained=json.valueToTree(Map.of("fence",original,"resultOriginSha256",item.resultOriginSha256(),
                            "scopeSha256",com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.hash(origin.executionScope()),"stopReceiptId",typed.receiptId(),
                            "stopReceiptSha256",com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.hash(typed)));
                } catch(java.io.IOException invalid) {throw new SecurityException("original pending stop invalid");}
            } else if(previous!=null) {
                for(var old:previous.path("retainedOrigins"))
                    if(old.path("fence").equals(json.valueToTree(original)) && old.path("resultOriginSha256").asText().equals(item.resultOriginSha256())) {retained=old;break;}
            }
            if(retained==null)throw new SecurityException("continuous pending origin proof unavailable");origins.add(retained);
        }
        var identities=new HashSet<String>();
        for(var item:pendingResults) {
            String key=item.resultOriginSha256()+":"+item.resultId();if(!identities.add(key))throw new SecurityException("duplicate pending result");
            var value=json.valueToTree(item);
            if(!item.fence().workerGeneration().equals(frozen.expectedGeneration()) && (previous==null || !contains(previous.path("retainedResults"),value)))
                throw new SecurityException("continuous pending result proof unavailable");
            results.add(value);
        }
        var conversationReceipts=new ArrayList<JsonNode>();var conversationIdentities=new HashSet<PendingConversationReceipt>();
        for(var item:pendingConversationReceipts) {
            var origin=item==null?null:wanted.get(item.resultOriginSha256());
            if(origin==null || origin.fence().conversationTurnId()==null || item.transportPayloadDigest()==null
                    || !item.transportPayloadDigest().matches("[a-f0-9]{64}") || !conversationIdentities.add(item))throw new SecurityException("invalid pending conversation receipt");
            var value=json.valueToTree(item);
            if(!origin.fence().workerGeneration().equals(frozen.expectedGeneration()) && (previous==null || !contains(previous.path("retainedConversationReceipts"),value)))
                throw new SecurityException("continuous pending conversation receipt unavailable");
            conversationReceipts.add(value);
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("retainedConversationReceipts",json.valueToTree(conversationReceipts));
        var checkpoints=new ArrayList<JsonNode>();var checkpointIdentities=new HashSet<PendingCompletionCheckpoint>();
        for(var item:pendingCompletionCheckpoints) {
            var origin=item==null?null:wanted.get(item.resultOriginSha256());
            if(origin==null || origin.fence().dispatchId()==null || !com.aliyun.autowonder.dispatch.DispatchResultCoordinator.validResultId(item.resultId())
                    || item.checkpointSeq()==null || item.checkpointSeq().value()==0 || item.archiveSizeBytes()==null || item.archiveSizeBytes().value()==0
                    || item.archiveSha256()==null || !item.archiveSha256().matches("[a-f0-9]{64}") || !checkpointIdentities.add(item)
                    || pendingResults.stream().noneMatch(r->r.resultOriginSha256().equals(item.resultOriginSha256()) && r.resultId().equals(item.resultId())))throw new SecurityException("invalid original completion checkpoint");
            var value=json.valueToTree(item);
            if(!origin.fence().workerGeneration().equals(frozen.expectedGeneration()) && (previous==null || !contains(previous.path("retainedCompletionCheckpoints"),value)))throw new SecurityException("continuous completion checkpoint unavailable");
            checkpoints.add(value);
        }
        var taskReceipts=new ArrayList<JsonNode>();var taskIdentities=new HashSet<PendingTaskReceipt>();
        for(var item:pendingTaskReceipts) {
            var origin=item==null?null:wanted.get(item.resultOriginSha256());
            if(origin==null || origin.fence().dispatchId()==null || item.transportPayloadDigest()==null || !item.transportPayloadDigest().matches("[a-f0-9]{64}") || !taskIdentities.add(item))throw new SecurityException("invalid original task receipt");
            var value=json.valueToTree(item);
            if(!origin.fence().workerGeneration().equals(frozen.expectedGeneration()) && (previous==null || !contains(previous.path("retainedTaskReceipts"),value)))throw new SecurityException("continuous task receipt unavailable");
            taskReceipts.add(value);
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("retainedCompletionCheckpoints",json.valueToTree(checkpoints));
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("retainedTaskReceipts",json.valueToTree(taskReceipts));
        var publications=new ArrayList<JsonNode>();var publicationIdentities=new HashSet<PendingCompletionPublication>();
        for(var item:pendingCompletionPublications) {
            var origin=item==null?null:wanted.get(item.resultOriginSha256());
            if(origin==null || origin.fence().dispatchId()==null || item.path()==null || item.path().contains("\\") || item.path().startsWith("/")
                    || !java.nio.file.Path.of(item.path()).normalize().toString().equals(item.path())
                    || !(item.path().equals("result/runtime-result.json") || item.path().startsWith("observability/") || item.path().startsWith("artifacts/output/"))
                    || item.sha256()==null || !item.sha256().matches("[a-f0-9]{64}") || item.sizeBytes()==null || item.idempotencyKey()==null || item.idempotencyKey().isEmpty()
                    || item.metadataDigest()==null || !item.metadataDigest().matches("[a-f0-9]{64}") || !publicationIdentities.add(item)
                    || pendingResults.stream().noneMatch(r->r.resultOriginSha256().equals(item.resultOriginSha256()) && r.resultId().equals(item.resultId())))throw new SecurityException("invalid original completion publication");
            var value=json.valueToTree(item);
            if(!origin.fence().workerGeneration().equals(frozen.expectedGeneration()) && (previous==null || !contains(previous.path("retainedCompletionPublications"),value)))throw new SecurityException("continuous completion publication unavailable");
            publications.add(value);
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("retainedCompletionPublications",json.valueToTree(publications));
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("retainedNativeUsages",json.valueToTree(retainNativeUsages(wanted,frozen,previous,pendingNativeUsages)));
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("retainedOrigins",json.valueToTree(origins));
        ((com.fasterxml.jackson.databind.node.ObjectNode)incoming).set("retainedResults",json.valueToTree(results));
    }
    private void addPending(Map<String,PendingOrigin> wanted,PendingOrigin item) {
        if(item==null || item.fence()==null || item.resultOriginSha256()==null || !item.resultOriginSha256().matches("[a-f0-9]{64}"))throw new SecurityException("invalid pending origin");
        ManagedProtocol.managed("executionFence/v1",item.fence());
        var prior=wanted.putIfAbsent(item.resultOriginSha256(),item);
        if(prior!=null&&!prior.equals(item))throw new SecurityException("pending origin conflict");
    }
    private static boolean contains(JsonNode array,JsonNode value) {for(var item:array)if(item.equals(value))return true;return false;}
    /** Replacement must carry the exact protected configuration frozen with the expected config version. */
    static void requireReplacementConfiguration(ExecutorDO binding,Decimal expectedConfigVersion,
            RuntimeReadinessVerifier.AppliedWorker applied) {
        var config=ManagedBindingConfiguration.of(binding);
        if(binding.getConfigVersion().longValue()!=expectedConfigVersion.value()
                || !config.configVersion().equals(applied.configVersion())
                || !config.configRef().equals(applied.configRef())
                || !config.configSha256().equals(applied.configSha256()))
            throw new IllegalStateException("replacement configuration changed");
    }
    private void verifyBoot(RuntimeInstanceDO row,RuntimeInstanceOperationDO op,BootRecord boot) {
        ManagedProtocol.managed("bootRecord/v1",boot);
        if(boot.revision().value()!=row.getCommitRevision() || !Objects.equals(boot.active(),op.getTargetDigest())
                || !"CLOSED".equals(boot.admissionState()) || boot.pending()!=null&& !"COMMITTED".equals(boot.pending().phase()))
            throw new IllegalStateException("accepted source BootRecord changed");
    }
    private ExecutorDO lockBinding(InstanceAuth auth,long executor) {
        var locked=jdbc.queryForList("SELECT id FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND management_mode='managed' AND is_deleted=0 FOR UPDATE",auth.tenantId(),auth.instanceId(),executor);
        var row=bindings.findManagedById(auth.tenantId(),executor);
        if(locked.size()!=1 || row==null || !Objects.equals(row.getTenantId(),auth.tenantId()) || !Objects.equals(row.getRuntimeInstanceId(),auth.instanceId())
                || !"managed".equals(row.getManagementMode()) || !Integer.valueOf(0).equals(row.getIsDeleted())) throw new SecurityException("target binding unavailable");
        return row;
    }
    private RuntimeInstanceOperationDO operation(InstanceAuth auth,String request) {
        var op=operations.findByRequest(auth.tenantId(),auth.instanceId(),request);
        if(op==null || !isWorkerOperation(op.getOperationType())) throw new SecurityException("Worker operation unavailable");return op;
    }
    private Scope scope(RuntimeInstanceOperationDO op) {
        try {return json.treeToValue(tree(op.getFrozenInventory()).path("workerTransition"),Scope.class);}
        catch(Exception invalid) {throw new IllegalStateException("frozen Worker scope unavailable");}
    }
    private JsonNode tree(String value) {try {if(value==null||RuntimeInstanceService.utf8Bytes(value)>4*1024*1024)throw new IllegalArgumentException();return json.readTree(value);}catch(Exception invalid){throw new IllegalStateException("bounded lifecycle evidence unavailable");}}
    private String encode(Object value) {try {var raw=json.writeValueAsString(value);if(RuntimeInstanceService.utf8Bytes(raw)>4*1024*1024)throw new IllegalArgumentException();return raw;}catch(Exception invalid){throw new IllegalStateException("bounded lifecycle evidence unavailable");}}
    private RuntimeInstanceOperationService.ProofAck proofAck(RuntimeInstanceDO row,RuntimeInstanceOperationDO op) {return new RuntimeInstanceOperationService.ProofAck(op.getRequestId(),op.getRequestId()+":worker",op.getPhase(),fence(row));}
    private static String storedState(String value) {return "RUNNING".equals(value)?"READY":value;}
    private static ControlFence fence(RuntimeInstanceDO row) {return new ControlFence(Decimal.of(row.getManagerEpoch()),Decimal.of(row.getDesiredRevision()),Decimal.of(row.getCommitRevision()));}
    private static String unitName(RuntimeInstanceDO row,long id,long generation) {return "autowonder-"+row.getInstallationId()+"-worker-"+id+"-"+generation+".service";}
    private static boolean text(String value) {return value!=null&&!value.isBlank()&&value.length()<=512;}
    private static boolean normalized(String value) {try{return value!=null&&value.length()<=4096&&value.startsWith("/")&&java.nio.file.Path.of(value).normalize().toString().equals(value)&&!value.equals("/");}catch(Exception invalid){return false;}}
}
