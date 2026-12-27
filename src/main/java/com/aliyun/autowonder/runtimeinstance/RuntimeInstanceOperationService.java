package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;

import com.aliyun.autowonder.executor.RuntimeVersion;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** Durable instance operations. Row lock + DB CAS serialize every platform node. */
@Service
public class RuntimeInstanceOperationService {
    public RuntimeInstanceOperationDO requestedOperation(InstanceAuth auth,String requestId) {
        RuntimeInstanceService.requireScope(auth,Scope.MANAGER);
        service.require(auth,false);
        RuntimeInstanceService.validRequestId(requestId);
        return operations.findByRequest(auth.tenantId(),auth.instanceId(),requestId);
    }
    public record OperationRequest(
            String requestId, String operationType, String targetRelease, String targetDigest,
            Long expectedManagerEpoch, ManagedProtocol.Decimal targetExecutorId,
            ManagedProtocol.Decimal expectedGeneration, ManagedProtocol.Decimal expectedConfigVersion,
            String restartMode) {
        public OperationRequest(String requestId,String operationType,String targetRelease,String targetDigest) {
            this(requestId,operationType,targetRelease,targetDigest,null,null,null,null,null);
        }
        public OperationRequest(String requestId,String operationType,String targetRelease,String targetDigest,Long epoch) {
            this(requestId,operationType,targetRelease,targetDigest,epoch,null,null,null,null);
        }
        public OperationRequest {
            RuntimeInstanceService.validRequestId(requestId);
            boolean implicitStop="STOP".equals(operationType) && targetRelease==null && targetDigest==null;
            if (operationType==null || !Set.of("UPGRADE", "STOP", "RESTART", "RECOVER").contains(operationType)
                    || !implicitStop && (targetRelease==null || targetRelease.isBlank() || targetRelease.length()>128
                    || targetDigest==null || !targetDigest.matches("[0-9a-f]{64}")))
                throw new IllegalArgumentException("invalid operation target");
            boolean worker=Set.of("RESTART","RECOVER").contains(operationType);
            if(worker && (targetExecutorId==null || targetExecutorId.value()==0 || expectedGeneration==null
                    || expectedGeneration.value()==0 || expectedConfigVersion==null || expectedConfigVersion.value()==0
                    || restartMode==null || !Set.of("","WHEN_IDLE","FORCE").contains(restartMode)))
                throw new IllegalArgumentException("complete Worker transition scope required");
            if(!worker && (targetExecutorId!=null || expectedGeneration!=null || expectedConfigVersion!=null || restartMode!=null))
                throw new IllegalArgumentException("unexpected Worker transition scope");
        }
    }

    public record CommitReceipt(
            String requestId, long managerEpoch, String targetDigest, String receiptId) {}

    public record CommitAck(String requestId, String receiptId, String phase) {}

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    public record ClosedWorker(ManagedProtocol.WorkerSnapshot source, boolean unitInactive,
            boolean nativeProducersClosed, boolean usageTransferred) {}
    public record UnstartedStopped(ManagedProtocol.Decimal executorId,ManagedProtocol.Decimal generation,ManagedProtocol.Decimal configVersion) {}
    public record StoppedHandoff(ManagedProtocol.Decimal executorId,ManagedProtocol.Decimal generation,ManagedProtocol.Decimal configVersion,String handoffId,String rootIdentity) {}
    public record CandidateReceipt(String txId,String targetDigest,ManagedProtocol.Decimal commitRevision,
            ManagedProtocol.BootRecord actualBootRecord,List<ManagedProtocol.WorkerSnapshot> frozenInventory,
            List<ClosedWorker> closedWorkers,List<ManagedProtocol.WorkerSnapshot> workers,ManagedProtocol.BootRecord sourceBootRecord,List<UnstartedStopped> unstartedStopped,List<StoppedHandoff> stoppedHandoffs,@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) List<RuntimeReadinessVerifier.AppliedWorker> appliedWorkers) {
        public CandidateReceipt(String txId,String targetDigest,ManagedProtocol.Decimal commitRevision,ManagedProtocol.BootRecord actualBootRecord,List<ManagedProtocol.WorkerSnapshot> frozenInventory,List<ClosedWorker> closedWorkers,List<ManagedProtocol.WorkerSnapshot> workers,ManagedProtocol.BootRecord sourceBootRecord,List<UnstartedStopped> unstartedStopped,List<StoppedHandoff> stoppedHandoffs) {this(txId,targetDigest,commitRevision,actualBootRecord,frozenInventory,closedWorkers,workers,sourceBootRecord,unstartedStopped,stoppedHandoffs,List.of());}
        public CandidateReceipt(String txId,String targetDigest,ManagedProtocol.Decimal commitRevision,ManagedProtocol.BootRecord actualBootRecord,List<ManagedProtocol.WorkerSnapshot> frozenInventory,List<ClosedWorker> closedWorkers,List<ManagedProtocol.WorkerSnapshot> workers,ManagedProtocol.BootRecord sourceBootRecord,List<UnstartedStopped> unstartedStopped) {this(txId,targetDigest,commitRevision,actualBootRecord,frozenInventory,closedWorkers,workers,sourceBootRecord,unstartedStopped,List.of());}
        public CandidateReceipt(String txId,String targetDigest,ManagedProtocol.Decimal commitRevision,ManagedProtocol.BootRecord actualBootRecord,List<ManagedProtocol.WorkerSnapshot> frozenInventory,List<ClosedWorker> closedWorkers,List<ManagedProtocol.WorkerSnapshot> workers,ManagedProtocol.BootRecord sourceBootRecord) {this(txId,targetDigest,commitRevision,actualBootRecord,frozenInventory,closedWorkers,workers,sourceBootRecord,List.of());}
        public CandidateReceipt {appliedWorkers=appliedWorkers==null?List.of():List.copyOf(appliedWorkers);stoppedHandoffs=stoppedHandoffs==null?List.of():List.copyOf(stoppedHandoffs);unstartedStopped=unstartedStopped==null?List.of():List.copyOf(unstartedStopped);}
    }
    public record StopProof(String requestId,ManagedProtocol.Decimal managerEpoch,String sourceDigest,ManagedProtocol.BootRecord actualBootRecord,List<ClosedWorker> closedWorkers) {}
    public record CommitProof(String requestId,ManagedProtocol.Decimal managerEpoch,CandidateReceipt receipt) {}
    public record ProofAck(String requestId,String receiptId,String phase,ManagedProtocol.ControlFence controlFence) {}
    public record FailureReceipt(String requestId,ManagedProtocol.Decimal managerEpoch,String outcome,String sourceDigest,
            ManagedProtocol.BootRecord actualBootRecord,List<ClosedWorker> closedWorkers) {
        public FailureReceipt(String requestId,long managerEpoch,String outcome,String sourceDigest,ManagedProtocol.BootRecord actualBootRecord,List<ClosedWorker> closedWorkers) {this(requestId,ManagedProtocol.Decimal.of(managerEpoch),outcome,sourceDigest,actualBootRecord,closedWorkers);}
        public FailureReceipt {
            RuntimeInstanceService.validRequestId(requestId);
            if(managerEpoch==null)throw new IllegalArgumentException("Manager epoch required");
            boolean firstBlocked="BLOCKED".equals(outcome)&&"".equals(sourceDigest)&&actualBootRecord!=null
                    && Objects.toString(actualBootRecord.active(),"").isEmpty()&&Objects.toString(actualBootRecord.lastGood(),"").isEmpty()
                    && actualBootRecord.revision()!=null&&actualBootRecord.revision().value()==1&&actualBootRecord.pending()!=null
                    && requestId.equals(actualBootRecord.pending().txId())&&"VERIFYING".equals(actualBootRecord.pending().phase());
            if(!Set.of("FAILED","ROLLED_BACK","BLOCKED").contains(Objects.toString(outcome,""))
                    || (!firstBlocked&&(sourceDigest==null || !sourceDigest.matches("[a-f0-9]{64}"))) || actualBootRecord==null
                    || closedWorkers==null || closedWorkers.size()>256) throw new IllegalArgumentException("complete failure facts required");
            ManagedProtocol.managed("bootRecord/v1",actualBootRecord);
            closedWorkers=List.copyOf(closedWorkers);
        }
    }
    static boolean preSwitchFailure(String phase,FailureReceipt receipt) {
        return Set.of("REQUESTED","STAGING","WAITING_FOR_IDLE").contains(phase)
                && "FAILED".equals(receipt.outcome()) && receipt.sourceDigest().equals(receipt.actualBootRecord().active())
                && (receipt.actualBootRecord().pending()==null
                    || "COMMITTED".equals(receipt.actualBootRecord().pending().phase())
                        && !receipt.requestId().equals(receipt.actualBootRecord().pending().txId())
                        && receipt.sourceDigest().equals(receipt.actualBootRecord().pending().targetDigest()))
                && "CLOSED".equals(receipt.actualBootRecord().admissionState());
    }
    private RuntimeWorkerLifecycleService workerLifecycle;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setWorkerLifecycle(RuntimeWorkerLifecycleService value) { workerLifecycle=value; }
    private RuntimeWorkerLifecycleService workerLifecycle() {
        if(workerLifecycle==null) throw new ManagedCompatibilityGate.Unavailable("Worker lifecycle unavailable");
        return workerLifecycle;
    }
    private final RuntimeInstanceDao instances;
    private final RuntimeInstanceOperationDao operations;
    private final RuntimeInstanceService service;
    private final RuntimeReleaseController releases;
    private final ObjectMapper json = new ObjectMapper();

    public RuntimeInstanceOperationService(
            RuntimeInstanceDao instances,
            RuntimeInstanceOperationDao operations,
            RuntimeInstanceService service,
            RuntimeReleaseController releases) {
        this.instances = instances;
        this.operations = operations;
        this.service = service;
        this.releases = releases;
    }

    /** Bootstrap and Manager read only this instance's accepted or frozen release candidates. */
    @Transactional(readOnly = true)
    public RuntimeReleaseController.SignedManifest repairManifest(InstanceAuth auth, String digest) {
        if (auth == null || auth.scope() != Scope.BOOTSTRAP && auth.scope() != Scope.MANAGER)
            throw new SecurityException("runtime release reader scope denied");
        if (digest == null || !digest.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("invalid repair digest");
        if (auth != null && auth.scope() == Scope.MANAGER) {
            var staging = service.managerStagingTarget(auth, digest);
            if (staging != null)
                return frozenManifest(staging, service.manifest(service.require(auth, false)));
        }
        RuntimeInstanceDO instance = service.require(auth, false);
        var initial = service.manifest(instance);
        if (instance.getActiveOperationId() != null) {
            var pending = operations.findById(auth.tenantId(), auth.instanceId(), instance.getActiveOperationId());
            if (authorizedOperation(pending, auth) && "UPGRADE".equals(pending.getOperationType())
                    && Set.of("STAGING", "WAITING_FOR_IDLE", "DRAINING", "SWITCHING", "VERIFYING").contains(pending.getPhase())
                    && digest.equals(pending.getTargetDigest()))
                return frozenManifest(pending, initial);
        }
        var committed = operations.findLatestCommittedUpgrade(auth.tenantId(), auth.instanceId());
        if (committed != null) {
            if (!authorizedOperation(committed, auth) || !"UPGRADE".equals(committed.getOperationType())
                    || !"COMMITTED".equals(committed.getPhase()) || committed.getReceipt() == null
                    || !digest.equals(committed.getTargetDigest()))
                throw new SecurityException("release not authorized for repair");
            return frozenManifest(committed, initial);
        }
        if (digest.equals(initial.digest())) return initial;
        throw new SecurityException("release not authorized for repair");
    }

    private boolean authorizedOperation(RuntimeInstanceOperationDO op, InstanceAuth auth) {
        return op != null && Objects.equals(op.getTenantId(), auth.tenantId())
                && Objects.equals(op.getRuntimeInstanceId(), auth.instanceId());
    }

    private RuntimeReleaseController.SignedManifest frozenManifest(RuntimeInstanceOperationDO op,
            RuntimeReleaseController.SignedManifest initial) {
        if (op.getFrozenInventory() == null || RuntimeInstanceService.utf8Bytes(op.getFrozenInventory()) > 4 * 1024 * 1024)
            throw new IllegalStateException("frozen release unavailable");
        try {
            var value = json.treeToValue(json.readTree(op.getFrozenInventory()).get("manifest"), RuntimeReleaseController.SignedManifest.class);
            return releases.validateRepairManifest(value, op.getTargetRelease(), op.getTargetDigest(), initial.os(), initial.arch());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("frozen release unavailable");
        }
    }

    public String recommendedVersion() {
        return releases.recommendedVersion();
    }

    @Transactional
    public com.aliyun.autowonder.executor.dto.ExecutorUpdateVO requestUpgradeForBinding(
            com.aliyun.autowonder.executor.ExecutorDO binding, String targetRelease) {
        return requestUpgradeForBinding(binding, targetRelease, false);
    }

    @Transactional
    public com.aliyun.autowonder.executor.dto.ExecutorUpdateVO requestAutomaticUpgradeForBinding(
            com.aliyun.autowonder.executor.ExecutorDO binding) {
        return requestUpgradeForBinding(binding, null, true);
    }

    private com.aliyun.autowonder.executor.dto.ExecutorUpdateVO requestUpgradeForBinding(
            com.aliyun.autowonder.executor.ExecutorDO binding, String targetRelease, boolean automatic) {
        if (!"managed".equals(binding.getManagementMode())
                || binding.getRuntimeInstanceId() == null)
            throw new SecurityException("managed instance required");
        service.enabled();
        // Generate identity from the durable committed generation while holding the same lock
        // used to acquire the operation. A later A -> B -> A must not replay historical A.
        RuntimeInstanceDO instance =
                instances.lockById(binding.getTenantId(), binding.getRuntimeInstanceId());
        if (instance == null) throw new SecurityException("instance missing");
        if(instance.getActiveOperationId()!=null) {
            var active=operations.findById(binding.getTenantId(),binding.getRuntimeInstanceId(),instance.getActiveOperationId());
            if(active==null||!"UPGRADE".equals(active.getOperationType())||(targetRelease!=null&&!targetRelease.equals(active.getTargetRelease())))throw new IllegalStateException("instance operation active");
            return upgradeView(active);
        }
        var committed = operations.findLatestCommittedUpgrade(instance.getTenantId(), instance.getId());
        boolean hasAcceptedCommit = acceptedCommitMatches(instance, committed);
        if (automatic) {
            targetRelease = releases.recommendedVersion();
            String installed = hasAcceptedCommit ? committed.getTargetRelease() : instance.getObservedRelease();
            if (!RuntimeVersion.isBehind(installed, targetRelease)) return null;
        }
        var initial = service.manifest(instance);
        var manifest =
                targetRelease == null
                        ? releases.recommended(initial.os(), initial.arch())
                        : releases.byRelease(targetRelease, initial.os(), initial.arch());
        if (hasAcceptedCommit && manifest.releaseKey().equals(committed.getTargetRelease())
                && manifest.digest().equals(committed.getTargetDigest())) {
            var view = new com.aliyun.autowonder.executor.dto.ExecutorUpdateVO();
            view.setTargetVersion(manifest.releaseKey());
            view.setStatus("SUCCESS");
            return view;
        }
        var auth =
                new InstanceAuth(
                        binding.getTenantId(),
                        binding.getRuntimeInstanceId(),
                        Long.parseLong(instance.getWorkspaceAuthorization()),
                        Scope.MANAGER);
        String requestId="upgrade-"+instance.getId()+"-"+instance.getCommitRevision()+"-"+manifest.digest();
        var previous=operations.findByRequest(auth.tenantId(),auth.instanceId(),requestId);
        if(previous!=null&&"FAILED".equals(previous.getPhase())) {
            Long latest=operations.findLatestId(auth.tenantId(),auth.instanceId());if(latest==null)throw new IllegalStateException("failed operation history unavailable");
            try {var hash=java.security.MessageDigest.getInstance("SHA-256").digest((requestId+"|retry-after|"+latest).getBytes(java.nio.charset.StandardCharsets.UTF_8));requestId="upgrade-retry-"+instance.getId()+"-"+java.util.HexFormat.of().formatHex(hash);}
            catch(java.security.NoSuchAlgorithmException invalid){throw new IllegalStateException("operation identity unavailable",invalid);}
        }
        var op=requestOperation(auth,new OperationRequest(requestId,"UPGRADE",manifest.releaseKey(),manifest.digest()),initial.os(),initial.arch());
        return upgradeView(op);
    }
    private boolean acceptedCommitMatches(RuntimeInstanceDO instance, RuntimeInstanceOperationDO committed) {
        if (instance.getActiveOperationId() != null || instance.getCommitRevision() == null
                || instance.getCommitRevision() <= 0 || committed == null || committed.getReceipt() == null
                || committed.getTargetDigest() == null) return false;
        return acceptedArtifactRevision(committed) == instance.getCommitRevision();
    }
    private static long acceptedArtifactRevision(RuntimeInstanceOperationDO committed) {
        if(committed==null || committed.getReceipt()==null || committed.getTargetDigest()==null
                || committed.getRequestId()==null) return -1;
        try {
            var receipt=new ObjectMapper().readTree(committed.getReceipt()).path("receipt");
            var boot=receipt.path("actualBootRecord");
            String digest=committed.getTargetDigest(), revision=receipt.path("commitRevision").asText();
            if(!revision.matches("[1-9][0-9]{0,18}") || !committed.getRequestId().equals(receipt.path("txId").asText())
                    || !digest.equals(receipt.path("targetDigest").asText()) || !revision.equals(boot.path("revision").asText())
                    || !digest.equals(boot.path("active").asText())
                    || !committed.getRequestId().equals(boot.path("pending").path("txId").asText())
                    || !"COMMITTED".equals(boot.path("pending").path("phase").asText())) return -1;
            return Long.parseLong(revision);
        } catch (java.io.IOException | NumberFormatException invalid) { return -1; }
    }
    static RuntimeReleaseController.SignedManifest installedManifest(RuntimeInstanceDO row,
            RuntimeInstanceOperationDO committed, RuntimeReleaseController.SignedManifest initial,
            RuntimeInstanceOperationDO stopped) {
        if(row.getCommitRevision()==null || row.getCommitRevision()<=0)
            throw new IllegalStateException("installed artifact required");
        if(committed==null) {
            if(initial==null || !Objects.equals(initial.releaseKey(),row.getObservedRelease())
                    || !Objects.equals(initial.releaseKey(),row.getDesiredRelease())
                    || stopped==null || !"STOP".equals(stopped.getOperationType()) || !"COMMITTED".equals(stopped.getPhase()))
                throw new IllegalStateException("accepted bootstrap artifact unavailable");
            try {
                var proof=new ObjectMapper().readTree(stopped.getReceipt());var boot=proof.path("actualBootRecord");
                if(!Objects.equals(initial.digest(),stopped.getTargetDigest())
                        || !initial.digest().equals(proof.path("sourceDigest").asText())
                        || !initial.digest().equals(boot.path("active").asText())
                        || !Long.toString(row.getCommitRevision()).equals(boot.path("revision").asText())
                        || !"CLOSED".equals(boot.path("admissionState").asText()))
                    throw new IllegalStateException("accepted bootstrap boot unavailable");
                return initial;
            } catch(java.io.IOException | IllegalArgumentException invalid) {
                throw new IllegalStateException("accepted bootstrap boot unavailable",invalid);
            }
        }
        long revision=acceptedArtifactRevision(committed);
        if(!Objects.equals(row.getTenantId(),committed.getTenantId()) || !Objects.equals(row.getId(),committed.getRuntimeInstanceId())
                || !"UPGRADE".equals(committed.getOperationType()) || !"COMMITTED".equals(committed.getPhase())
                || revision<=0 || revision>row.getCommitRevision() || committed.getFrozenInventory()==null
                || RuntimeInstanceService.utf8Bytes(committed.getFrozenInventory())>4*1024*1024)
            throw new IllegalStateException("accepted installed artifact unavailable");
        try {
            var json=new ObjectMapper();
            var manifest=json.treeToValue(json.readTree(committed.getFrozenInventory()).get("manifest"),RuntimeReleaseController.SignedManifest.class);
            if(manifest==null || !Objects.equals(committed.getTargetRelease(),manifest.releaseKey())
                    || !Objects.equals(committed.getTargetDigest(),manifest.digest()) || manifest.os()==null || manifest.arch()==null)
                throw new IllegalStateException("accepted installed manifest mismatch");
            return manifest;
        } catch(java.io.IOException invalid) { throw new IllegalStateException("accepted installed manifest unavailable",invalid); }
    }
    private com.aliyun.autowonder.executor.dto.ExecutorUpdateVO upgradeView(RuntimeInstanceOperationDO op) {
        var view = new com.aliyun.autowonder.executor.dto.ExecutorUpdateVO();
        view.setTaskId(op.getId());
        view.setRequestId(op.getRequestId());
        view.setTargetVersion(op.getTargetRelease());
        view.setStatus(op.getPhase());
        return view;
    }

    @Transactional
    public RuntimeInstanceOperationDO requestByPrincipal(
            long instanceId,
            RuntimeInstanceService.AuthenticatedPrincipal principal,
            OperationRequest request) {
        var auth =
                new InstanceAuth(
                        principal.tenantId(), instanceId, principal.workspaceId(), Scope.MANAGER);
        var instance = service.require(auth, true);
        var initial = service.manifest(instance);
        return requestOperation(auth, request, initial.os(), initial.arch());
    }

    @Transactional
    public RuntimeInstanceOperationDO requestOperation(
            InstanceAuth auth, OperationRequest request, String os, String arch) {
        return requestOperation(auth, request, os, arch, null);
    }

    @Transactional
    public RuntimeInstanceOperationDO requestLocalPackageUpgrade(RuntimeInstanceService.AuthenticatedPrincipal actor,
            long id, String requestId, RuntimeLocalPackageUpgradeService.Verified verified) {
        if (verified == null || verified.tenantId() != actor.tenantId() || verified.runtimeId() != id)
            throw new SecurityException("local upgrade instance mismatch");
        var manifest = verified.manifest();
        return requestOperation(new InstanceAuth(actor.tenantId(), id, actor.workspaceId(), Scope.MANAGER),
                new OperationRequest(requestId, "UPGRADE", manifest.releaseKey(), manifest.digest()),
                manifest.os(), manifest.arch(), verified);
    }

    private RuntimeInstanceOperationDO requestOperation(InstanceAuth auth, OperationRequest request,
            String os, String arch, RuntimeLocalPackageUpgradeService.Verified localPackage) {
        RuntimeInstanceService.requireScope(auth, Scope.MANAGER);
        if(RuntimeWorkerLifecycleService.isWorkerOperation(request.operationType()))
            return workerLifecycle().request(auth,request,false);
        RuntimeInstanceDO row = service.require(auth, true);
        if (localPackage != null && !Objects.equals(localPackage.sourceFingerprint(),
                RuntimeLocalPackageUpgradeService.fingerprint(row))) throw RuntimeLocalPackageUpgradeService.changed();
        if (request.expectedManagerEpoch != null
                && request.expectedManagerEpoch.longValue() != row.getManagerEpoch())
            throw new IllegalStateException("stale manager epoch");
        RuntimeInstanceOperationDO old =
                operations.findByRequest(auth.tenantId(), auth.instanceId(), request.requestId);
        if (old != null) {
            boolean implicitStop="STOP".equals(request.operationType) && request.targetRelease==null && request.targetDigest==null;
            if (!Objects.equals(old.getOperationType(), request.operationType)
                    || !implicitStop && (!Objects.equals(old.getTargetRelease(), request.targetRelease)
                    || !Objects.equals(old.getTargetDigest(), request.targetDigest)))
                throw new IllegalStateException("requestId target conflict");
            return old;
        }
        if (row.getActiveOperationId() != null)
            throw new IllegalStateException("instance operation active");
        RuntimeReleaseController.SignedManifest manifest;
        if (localPackage != null) {
            manifest = localPackage.manifest();
            var initial = service.manifest(row);
            if (!"UPGRADE".equals(request.operationType()) || !Objects.equals(os, initial.os())
                    || !Objects.equals(arch, initial.arch()) || !Objects.equals(manifest.releaseKey(), request.targetRelease())
                    || !Objects.equals(manifest.digest(), request.targetDigest()))
                throw new SecurityException("local upgrade target mismatch");
        } else if ("STOP".equals(request.operationType)) {
            manifest=installedManifest(row,operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId()),
                    service.manifest(row),operations.findLatestCommittedStop(auth.tenantId(),auth.instanceId()));
            if(!Objects.equals(os,manifest.os()) || !Objects.equals(arch,manifest.arch())
                    || request.targetRelease!=null && (!Objects.equals(request.targetRelease,manifest.releaseKey())
                    || !Objects.equals(request.targetDigest,manifest.digest())))
                throw new IllegalArgumentException("STOP target must match installed artifact");
        } else if ("UPGRADE".equals(request.operationType) && Long.valueOf(0).equals(row.getCommitRevision())) {
            var initial=service.manifest(row);
            boolean local="local-install-v1".equals(initial.keyId())
                    && Objects.equals(row.getDesiredRelease(),initial.releaseKey())
                    && Objects.equals(os,initial.os()) && Objects.equals(arch,initial.arch())
                    && Objects.equals(request.targetRelease,initial.releaseKey())
                    && Objects.equals(request.targetDigest,initial.digest())
                    && operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId())==null;
            manifest=local?initial:releases.exact(request.targetRelease,request.targetDigest,os,arch);
        } else manifest=releases.exact(request.targetRelease,request.targetDigest,os,arch);
        RuntimeInstanceOperationDO op = new RuntimeInstanceOperationDO();
        op.setTenantId(auth.tenantId());
        op.setRuntimeInstanceId(auth.instanceId());
        op.setRequestId(request.requestId);
        op.setOperationType(request.operationType);
        op.setTargetRelease("STOP".equals(request.operationType)?manifest.releaseKey():request.targetRelease);
        op.setTargetDigest("STOP".equals(request.operationType)?manifest.digest():request.targetDigest);
        op.setPhase("REQUESTED");
        op.setOpVersion(0L);
        // Entire affected binding inventory frozen; bounded pagination is revision checked, no
        // credentials included.
        List<ManagedProtocol.BindingSpec> bindings = new ArrayList<>();
        String cursor = null;
        do {
            var page = service.desiredSnapshot(auth, row.getDesiredRevision(), cursor);
            bindings.addAll(page.bindings());
            cursor = page.nextPageToken();
            if (bindings.size() > 10000)
                throw new IllegalStateException("instance inventory limit");
        } while (cursor != null);
        try {
            var deployments=service.deploymentInventory(auth);
            var frozen=new LinkedHashMap<String,Object>();frozen.put("manifest",manifest);frozen.put("snapshotRevision",Long.toString(row.getDesiredRevision()));frozen.put("bindings",bindings);frozen.put("deployments",deployments);frozen.put("previousRelease",Objects.toString(row.getObservedRelease(),""));
            if (localPackage != null) frozen.put("localPackage", localPackage.evidence());
            frozen.put("retainedStoppedDispositions",ManagedStopDisposition.carry(row,bindings,deployments,operations.findLatestCommittedStop(auth.tenantId(),auth.instanceId()),operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId())));
            op.setFrozenInventory(json.writeValueAsString(frozen));
        } catch (Exception e) {
            throw new IllegalStateException("inventory encoding failed");
        }
        if (RuntimeInstanceService.utf8Bytes(op.getFrozenInventory()) > 4 * 1024 * 1024)
            throw new IllegalStateException("frozen inventory too large");
        operations.insert(op);
        if (instances.compareAndSetActiveOperation(
                        auth.tenantId(), auth.instanceId(), row.getManagerEpoch(), null, op.getId())
                != 1) throw new IllegalStateException("operation acquisition lost");
        row.setAdmissionState("CLOSED");
        if ("STOP".equals(request.operationType)) row.setLifecycleState("STOP_REQUESTED");
        service.save(row);
        return op;
    }

    /** Exact receipt replay ACK is durable; target and inventory are never recomputed on retry. */
    @Transactional
    public CommitAck confirmCommit(InstanceAuth auth, CommitReceipt receipt) {
        RuntimeInstanceService.requireScope(auth, Scope.MANAGER);
        service.require(auth,false);
        throw new IllegalArgumentException("actual Shell commit proof required; use commit-proof or stop-proof");
    }

    private boolean sameJson(String a, String b) {
        try {
            return json.readTree(a).equals(json.readTree(b));
        } catch (Exception e) {
            return false;
        }
    }

    @Transactional
    public RuntimeInstanceOperationDO advance(
            InstanceAuth auth,
            String requestId,
            String phase,
            long expectedVersion,
            long expectedEpoch) {
        RuntimeInstanceService.requireScope(auth, Scope.MANAGER);
        RuntimeInstanceDO row = service.require(auth, true);
        RuntimeInstanceOperationDO op =
                operations.findByRequest(auth.tenantId(), auth.instanceId(), requestId);
        List<String> phases =
                List.of(
                        "REQUESTED",
                        "STAGING",
                        "WAITING_FOR_IDLE",
                        "DRAINING",
                        "SWITCHING",
                        "VERIFYING");
        if (expectedEpoch != row.getManagerEpoch()
                || op == null
                || !Objects.equals(row.getActiveOperationId(), op.getId())
                || op.getOpVersion() != expectedVersion
                || phases.indexOf(op.getPhase()) < 0
                || phases.indexOf(phase) != phases.indexOf(op.getPhase()) + 1)
            throw new IllegalStateException("invalid operation phase");
        String previous = op.getPhase();
        op.setPhase(phase);
        if (operations.updatePhase(op, expectedVersion, previous) != 1)
            throw new IllegalStateException("operation phase changed");
        op.setOpVersion(expectedVersion + 1);
        return op;
    }

    @Transactional(readOnly=true)
    public RuntimeInstanceOperationDO activeOperation(InstanceAuth auth) {
        RuntimeInstanceService.requireScope(auth,Scope.MANAGER);
        var row=service.require(auth,false);
        return row.getActiveOperationId()==null?null:operations.findById(auth.tenantId(),auth.instanceId(),row.getActiveOperationId());
    }
    private String encodeProof(Object value) {
        try { var encoded=json.writeValueAsString(value);if(RuntimeInstanceService.utf8Bytes(encoded)>4*1024*1024) throw new IllegalArgumentException("operation proof too large");return encoded; }
        catch(java.io.IOException e) {throw new IllegalArgumentException("invalid operation proof",e);}
    }
    private List<ManagedProtocol.BindingSpec> frozenBindings(RuntimeInstanceOperationDO op) {
        try {var values=json.readTree(op.getFrozenInventory()).path("bindings");if(!values.isArray()||values.size()>256)throw new IllegalStateException("bounded frozen bindings required");var result=new ArrayList<ManagedProtocol.BindingSpec>();for(var value:values)result.add(ManagedBindingConfiguration.managerBinding(json.treeToValue(value,ManagedProtocol.BindingSpec.class)));return result;}
        catch(java.io.IOException e){throw new IllegalStateException("frozen bindings unavailable",e);}
    }
    private void closedWorkers(InstanceAuth auth,RuntimeInstanceOperationDO op,List<ClosedWorker> proofs) {closedWorkers(auth,op,proofs,List.of());}
    private void closedWorkers(InstanceAuth auth,RuntimeInstanceOperationDO op,List<ClosedWorker> proofs,List<UnstartedStopped> absent) {closedWorkers(auth,op,proofs,absent,List.of());}
    private void closedWorkers(InstanceAuth auth,RuntimeInstanceOperationDO op,List<ClosedWorker> proofs,List<UnstartedStopped> absent,List<StoppedHandoff> handoffs) {
        if(proofs==null||proofs.size()>256||jdbc==null)throw new IllegalStateException("closed Worker authority unavailable");
        var bindings=frozenBindings(op);var ids=new HashSet<Long>();int retired=0;
        for(var proof:proofs) {
            var source=proof.source();
            if(source==null||!proof.unitInactive()||!proof.nativeProducersClosed()||!proof.usageTransferred()||!ids.add(source.executorId().value()))throw new IllegalStateException("incomplete old Worker stop proof");
            ManagedProtocol.managed("workerSnapshot/v1",source);
            var binding=bindings.stream().filter(b->b.executorId().equals(source.executorId())).findFirst().orElse(null);
            if(binding==null) {
                // Retirement removes desired configuration before the original Worker finishes closing.
                var own=jdbc.queryForList("SELECT e.worker_generation FROM executor e JOIN runtime_instance r ON r.id=e.runtime_instance_id AND r.workspace_id=e.tenant_id WHERE e.tenant_id=? AND e.runtime_instance_id=? AND r.workspace_id=? AND e.id=? AND e.management_mode='managed' AND e.is_deleted=1 AND e.worker_generation=? AND r.lifecycle_state<>'DELETED' FOR UPDATE",auth.tenantId(),auth.instanceId(),auth.workspaceId(),source.executorId().value(),source.generation().value());
                if(own.size()!=1)throw new SecurityException("foreign retired Worker stop proof");
                retired++;
            } else {
                var own=jdbc.queryForList("SELECT worker_generation FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND management_mode='managed' AND is_deleted=0 FOR UPDATE",auth.tenantId(),auth.instanceId(),source.executorId().value());
                if(own.size()!=1)throw new SecurityException("binding stop scope changed");
                if("STOPPED".equals(binding.desiredState())&&((Number)own.get(0).get("worker_generation")).longValue()!=source.generation().value())throw new IllegalStateException("retained stopped generation changed");
            }
            // Receipt authority remains in each original dispatch/turn; an omitted
            // execution or a terminal business status is never accepted as stop.
            for(String table:List.of("dispatch","agent_conversation_turn")) {
                String owner=table.equals("dispatch")?"executor_id":"owner_executor_id";
                var unclosed=jdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=? AND "+owner+"=? AND owner_worker_generation=? AND execution_epoch>0 AND (execution_authority IS NULL OR COALESCE(JSON_TYPE(JSON_EXTRACT(execution_authority,'$.stopReceipt')),'NULL')<>'OBJECT' OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.fence.executionEpoch')),'')<>CAST(execution_epoch AS CHAR) OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.stopReceipt.fence.workerGeneration')),'')<>CAST(owner_worker_generation AS CHAR)) LIMIT 1 FOR UPDATE",auth.tenantId(),source.executorId().value(),source.generation().value());
                if(!unclosed.isEmpty())throw new IllegalStateException("old execution stop not accepted");
            }
        }
        validateStoppedHandoffs(auth,bindings,handoffs,ids);
        validateUnstarted(auth,bindings,absent,ids);
        if(ids.size()!=bindings.size()+retired||bindings.stream().anyMatch(b->!ids.contains(b.executorId().value())))throw new IllegalStateException("complete frozen Worker stop inventory required");
    }
    private void validateStoppedHandoffs(InstanceAuth auth,List<ManagedProtocol.BindingSpec> frozen,List<StoppedHandoff> handoffs,Set<Long> ids) {
        if(handoffs==null||handoffs.size()>256)throw new IllegalStateException("bounded accepted handoff inventory required");
        for(var h:handoffs) {
            if(h==null||h.executorId()==null||h.generation()==null||h.configVersion()==null||h.generation().value()!=1||!ids.add(h.executorId().value()))throw new IllegalStateException("invalid stopped handoff identity");
            var binding=frozen.stream().filter(b->b.executorId().equals(h.executorId())).findFirst().orElseThrow(()->new SecurityException("foreign stopped handoff"));
            if(!"STOPPED".equals(binding.desiredState())||!binding.configVersion().equals(h.configVersion()))throw new IllegalStateException("stopped handoff frozen binding changed");
            var rows=jdbc.queryForList("SELECT launch_config FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND management_mode='managed' AND worker_generation=1 AND desired_state='STOPPED' AND observed_config_version IS NULL AND config_version=? AND is_deleted=0 FOR UPDATE",auth.tenantId(),auth.instanceId(),h.executorId().value(),h.configVersion().value());
            if(rows.size()!=1)throw new IllegalStateException("stopped handoff owner changed");
            try {var accepted=json.readTree(rows.get(0).get("launch_config").toString()).path("runtimeStorageHandoff");var proof=accepted.path("proof");
                if(!accepted.path("runtimeInstanceId").asText().equals(Long.toString(auth.instanceId()))||!accepted.path("ownerMode").asText().equals("managed")||!proof.path("handoffId").asText().equals(h.handoffId())||!proof.path("executorId").asText().equals(Long.toString(h.executorId().value()))||!proof.path("rootIdentity").asText().equals(h.rootIdentity())||!proof.path("expectedMode").asText().equals("legacy")||!proof.path("oldTreeStopped").asBoolean()||proof.path("sourceBirths").isEmpty())throw new IllegalStateException("accepted historical handoff unavailable");
            }catch(java.io.IOException invalid){throw new IllegalStateException("accepted historical handoff invalid",invalid);}
            // Unlike unstartedStopped, genuine epoch0/terminal legacy history is
            // retained. Any unfinished owner still prevents this separate lineage.
            for(String table:List.of("dispatch","agent_conversation_turn")) {String owner=table.equals("dispatch")?"executor_id":"owner_executor_id";String terminal=table.equals("dispatch")?"'SUCCEEDED','FAILED','TIMEOUT','CANCELED'":"'SUCCESS','FAILED','CANCELED'";if(!jdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=? AND "+owner+"=? AND status NOT IN ("+terminal+") LIMIT 1 FOR UPDATE",auth.tenantId(),h.executorId().value()).isEmpty())throw new IllegalStateException("historical handoff still has unfinished owners");}
        }
    }
    private void validateUnstarted(InstanceAuth auth,List<ManagedProtocol.BindingSpec> bindings,List<UnstartedStopped> absent,Set<Long> ids) {
        if(absent==null||absent.size()>256)throw new IllegalStateException("bounded unstarted inventory required");
        for(var fact:absent) {
            if(fact==null||fact.executorId()==null||fact.generation()==null||fact.configVersion()==null||fact.generation().value()!=1||!ids.add(fact.executorId().value()))throw new IllegalStateException("invalid unstarted Worker fact");
            var binding=bindings.stream().filter(b->b.executorId().equals(fact.executorId())).findFirst().orElseThrow(()->new SecurityException("foreign unstarted Worker"));
            if(!"STOPPED".equals(binding.desiredState())||!binding.configVersion().equals(fact.configVersion()))throw new IllegalStateException("unstarted frozen binding mismatch");
            var own=jdbc.queryForList("SELECT id FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND management_mode='managed' AND is_deleted=0 AND worker_generation=1 AND config_version=? AND desired_state='STOPPED' AND observed_config_version IS NULL FOR UPDATE",auth.tenantId(),auth.instanceId(),fact.executorId().value(),fact.configVersion().value());
            if(own.size()!=1)throw new IllegalStateException("unstarted binding history changed");
            for(String table:List.of("dispatch","agent_conversation_turn")) {
                String owner=table.equals("dispatch")?"executor_id":"owner_executor_id";
                if(!jdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=? AND "+owner+"=? LIMIT 1 FOR UPDATE",auth.tenantId(),fact.executorId().value()).isEmpty())throw new IllegalStateException("unstarted Worker has execution history");
            }
        }
    }
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs) {return prepareWorkers(auth,requestId,epoch,proofs,List.of());}
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs,List<UnstartedStopped> absent) {return prepareWorkers(auth,requestId,epoch,proofs,absent,List.of());}
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs,List<UnstartedStopped> absent,List<StoppedHandoff> handoffs) {
        return prepareWorkers(auth,requestId,epoch,proofs,absent,handoffs,null,null,null,null,null);
    }
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs,List<UnstartedStopped> absent,List<StoppedHandoff> handoffs,ManagedProtocol.BootRecord actualBootRecord,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit sourceUnit,String previousTransitionRequestId,List<RuntimeWorkerLifecycleService.PendingOrigin> pendingOrigins,List<RuntimeWorkerLifecycleService.PendingResult> pendingResults) {
        return prepareWorkers(auth,requestId,epoch,proofs,absent,handoffs,actualBootRecord,sourceUnit,previousTransitionRequestId,pendingOrigins,pendingResults,List.of());
    }
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs,List<UnstartedStopped> absent,List<StoppedHandoff> handoffs,ManagedProtocol.BootRecord actualBootRecord,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit sourceUnit,String previousTransitionRequestId,List<RuntimeWorkerLifecycleService.PendingOrigin> pendingOrigins,List<RuntimeWorkerLifecycleService.PendingResult> pendingResults,List<RuntimeWorkerLifecycleService.PendingConversationReceipt> pendingConversationReceipts) {
        return prepareWorkers(auth,requestId,epoch,proofs,absent,handoffs,actualBootRecord,sourceUnit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,List.of(),List.of());
    }
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs,List<UnstartedStopped> absent,List<StoppedHandoff> handoffs,ManagedProtocol.BootRecord actualBootRecord,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit sourceUnit,String previousTransitionRequestId,List<RuntimeWorkerLifecycleService.PendingOrigin> pendingOrigins,List<RuntimeWorkerLifecycleService.PendingResult> pendingResults,List<RuntimeWorkerLifecycleService.PendingConversationReceipt> pendingConversationReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<RuntimeWorkerLifecycleService.PendingTaskReceipt> pendingTaskReceipts) {
        return prepareWorkers(auth,requestId,epoch,proofs,absent,handoffs,actualBootRecord,sourceUnit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,pendingCompletionCheckpoints,pendingTaskReceipts,List.of());
    }
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs,List<UnstartedStopped> absent,List<StoppedHandoff> handoffs,ManagedProtocol.BootRecord actualBootRecord,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit sourceUnit,String previousTransitionRequestId,List<RuntimeWorkerLifecycleService.PendingOrigin> pendingOrigins,List<RuntimeWorkerLifecycleService.PendingResult> pendingResults,List<RuntimeWorkerLifecycleService.PendingConversationReceipt> pendingConversationReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<RuntimeWorkerLifecycleService.PendingTaskReceipt> pendingTaskReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionPublication> pendingCompletionPublications) {
        return prepareWorkers(auth,requestId,epoch,proofs,absent,handoffs,actualBootRecord,sourceUnit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,pendingCompletionCheckpoints,pendingTaskReceipts,pendingCompletionPublications,List.of());
    }
    @Transactional
    public Object prepareWorkers(InstanceAuth auth,String requestId,long epoch,List<ClosedWorker> proofs,List<UnstartedStopped> absent,List<StoppedHandoff> handoffs,ManagedProtocol.BootRecord actualBootRecord,com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit sourceUnit,String previousTransitionRequestId,List<RuntimeWorkerLifecycleService.PendingOrigin> pendingOrigins,List<RuntimeWorkerLifecycleService.PendingResult> pendingResults,List<RuntimeWorkerLifecycleService.PendingConversationReceipt> pendingConversationReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionCheckpoint> pendingCompletionCheckpoints,List<RuntimeWorkerLifecycleService.PendingTaskReceipt> pendingTaskReceipts,List<RuntimeWorkerLifecycleService.PendingCompletionPublication> pendingCompletionPublications,List<RuntimeWorkerLifecycleService.PendingNativeUsage> pendingNativeUsages) {
        var candidate=operations.findByRequest(auth.tenantId(),auth.instanceId(),requestId);
        if(candidate!=null && RuntimeWorkerLifecycleService.isWorkerOperation(candidate.getOperationType()))
            return workerLifecycle().prepare(auth,requestId,epoch,proofs,actualBootRecord,sourceUnit,previousTransitionRequestId,pendingOrigins,pendingResults,pendingConversationReceipts,pendingCompletionCheckpoints,pendingTaskReceipts,pendingCompletionPublications,pendingNativeUsages);
        if(pendingNativeUsages!=null && !pendingNativeUsages.isEmpty())throw new SecurityException("native usage scopes require a Worker transition");
        handoffs=handoffs==null?List.of():List.copyOf(handoffs);
        absent=absent==null?List.of():List.copyOf(absent);
        RuntimeInstanceService.requireScope(auth,Scope.MANAGER);var row=service.require(auth,true);var op=operations.findByRequest(auth.tenantId(),auth.instanceId(),requestId);
        if(op==null||epoch!=row.getManagerEpoch()||!Objects.equals(row.getActiveOperationId(),op.getId())||!Set.of("DRAINING","SWITCHING","VERIFYING").contains(op.getPhase()))throw new IllegalStateException("operation not drained");
        String encoded=encodeProof(Map.of("workerPreparation",proofs,"unstartedStopped",absent,"stoppedHandoffs",handoffs));
        if(op.getReceipt()!=null) {
            try {var stored=json.readTree(op.getReceipt());
                if(stored.has("workerPreparation")) {if(!stored.path("workerPreparation").equals(json.valueToTree(proofs))||!stored.path("unstartedStopped").equals(json.valueToTree(absent))||!(stored.path("stoppedHandoffs").isMissingNode()&&handoffs.isEmpty()||stored.path("stoppedHandoffs").equals(json.valueToTree(handoffs))))throw new IllegalStateException("Worker preparation replay conflict");return Map.of("requestId",requestId,"prepared",true);}
                if(!"BLOCKED".equals(stored.path("outcome").asText()))throw new IllegalStateException("Worker preparation prior receipt unavailable");
            } catch(java.io.IOException invalid){throw new IllegalStateException("Worker preparation prior receipt invalid",invalid);}
        }
        closedWorkers(auth,op,proofs,absent,handoffs);
        var running=frozenBindings(op).stream().filter(b->Set.of("RUNNING","NO_NEW_ASSIGNMENTS").contains(b.desiredState())).map(b->b.executorId()).collect(java.util.stream.Collectors.toSet());
        for(var proof:proofs) if(running.contains(proof.source().executorId())&&jdbc.update("UPDATE executor SET worker_generation=worker_generation+1 WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND worker_generation=? AND worker_generation<9223372036854775807",auth.tenantId(),auth.instanceId(),proof.source().executorId().value(),proof.source().generation().value())!=1)throw new IllegalStateException("Worker generation changed");
        op.setReceipt(encoded);if(operations.updatePhase(op,op.getOpVersion(),op.getPhase())!=1)throw new IllegalStateException("Worker preparation changed");return Map.of("requestId",requestId,"prepared",true);
    }
    @Transactional
    public ProofAck confirmProof(InstanceAuth auth,CommitProof proof) {
        RuntimeInstanceService.requireScope(auth,Scope.MANAGER);var row=service.require(auth,true);var op=operations.findByRequest(auth.tenantId(),auth.instanceId(),proof.requestId());var receipt=proof.receipt();
        if(op!=null && RuntimeWorkerLifecycleService.isWorkerOperation(op.getOperationType()))return workerLifecycle().complete(auth,proof);
        if(op==null||receipt==null||proof.managerEpoch()==null||!proof.requestId().equals(receipt.txId())||!op.getTargetDigest().equals(receipt.targetDigest()))throw new SecurityException("commit proof target mismatch");
        String encoded=encodeProof(proof);
        if("COMMITTED".equals(op.getPhase())) {if(proof.managerEpoch().value()!=row.getManagerEpoch()||!sameCommitProof(encoded,op.getReceipt()))throw new IllegalStateException("commit proof replay conflict");return replayProofAck(row,op);}
        if(row.getManagerEpoch()!=proof.managerEpoch().value()||!Objects.equals(row.getActiveOperationId(),op.getId())||!"VERIFYING".equals(op.getPhase()))throw new IllegalStateException("operation not verifying");
        var boot=receipt.actualBootRecord();if(boot==null)throw new IllegalArgumentException("actual BootRecord required");ManagedProtocol.managed("bootRecord/v1",boot);
        if(boot.pending()==null||!"COMMITTED".equals(boot.pending().phase())||!receipt.txId().equals(boot.pending().txId())||!receipt.targetDigest().equals(boot.active())||!receipt.targetDigest().equals(boot.pending().targetDigest())||!boot.revision().equals(receipt.commitRevision())||!Objects.equals(boot.pending().frozenInventory(),receipt.frozenInventory())||!"CLOSED".equals(boot.admissionState())||boot.revision().value()<=row.getCommitRevision())throw new IllegalStateException("Shell commit fact mismatch");
        var sourceBoot=receipt.sourceBootRecord();if(sourceBoot==null)throw new IllegalArgumentException("actual precommit BootRecord required");ManagedProtocol.managed("bootRecord/v1",sourceBoot);
        if(sourceBoot.pending()==null||!"VERIFYING".equals(sourceBoot.pending().phase())||!receipt.txId().equals(sourceBoot.pending().txId())||!receipt.targetDigest().equals(sourceBoot.pending().targetDigest())||!Objects.equals(sourceBoot.pending().frozenInventory(),receipt.frozenInventory())||sourceBoot.revision().value()+1!=boot.revision().value()||!Objects.equals(Objects.toString(boot.lastGood(),""),Objects.toString(sourceBoot.active(),""))||!"CLOSED".equals(sourceBoot.admissionState()))throw new IllegalStateException("precommit Shell fact mismatch");
        boolean initial=row.getCommitRevision()==0&&operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId())==null&&sourceBoot.revision().value()==1&&Objects.toString(sourceBoot.active(),"").isEmpty()&&Objects.toString(sourceBoot.lastGood(),"").isEmpty()&&receipt.frozenInventory().isEmpty();
        if(initial) {if(receipt.closedWorkers()==null||!receipt.closedWorkers().isEmpty())throw new IllegalStateException("first install has no source Workers");var absentIds=new HashSet<Long>();validateStoppedHandoffs(auth,frozenBindings(op),receipt.stoppedHandoffs(),absentIds);validateUnstarted(auth,frozenBindings(op),receipt.unstartedStopped(),absentIds);if(absentIds.size()!=frozenBindings(op).stream().filter(b->"STOPPED".equals(b.desiredState())).count())throw new IllegalStateException("first install stopped inventory incomplete");}
        else {if(!Objects.equals(sourceBoot.active(),acceptedActiveDigest(auth))||sourceBoot.revision().value()!=row.getCommitRevision()+1)throw new IllegalStateException("upgrade source commit mismatch");closedWorkers(auth,op,receipt.closedWorkers(),receipt.unstartedStopped(),receipt.stoppedHandoffs());
            if(receipt.frozenInventory().size()!=receipt.closedWorkers().size())throw new IllegalStateException("complete original frozen Worker inventory required");
            var matched=new HashSet<ManagedProtocol.Decimal>();
            for(var closed:receipt.closedWorkers()) {var source=closed.source();var frozen=receipt.frozenInventory().stream().filter(w->w.executorId().equals(source.executorId())).findFirst().orElseThrow(()->new IllegalStateException("source Worker absent from Shell frozen inventory"));
                if(!matched.add(source.executorId())||!source.generation().equals(frozen.generation())||!source.processBirthId().equals(frozen.processBirthId())||!source.unitId().equals(frozen.unitId())||!source.canonicalDataRoot().equals(frozen.canonicalDataRoot())||!source.storageRevision().equals(frozen.storageRevision())||!source.proxyScope().equals(frozen.proxyScope()))throw new IllegalStateException("closed source differs from immutable Shell inventory");
            }
        }
        var bindings=frozenBindings(op).stream().filter(b->Set.of("RUNNING","NO_NEW_ASSIGNMENTS").contains(b.desiredState())).toList();if(receipt.workers()==null||receipt.workers().size()!=bindings.size())throw new IllegalStateException("new Worker inventory incomplete");var seen=new HashSet<Long>();
        for(var worker:receipt.workers()) {
            ManagedProtocol.managed("workerSnapshot/v1",worker);
            if(!seen.add(worker.executorId().value())||!worker.executions().isEmpty()||bindings.stream().noneMatch(b->b.executorId().equals(worker.executorId())))throw new IllegalStateException("candidate inventory mismatch or executed before commit");
            long currentGeneration=jdbc.queryForObject("SELECT worker_generation FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=?",Long.class,auth.tenantId(),auth.instanceId(),worker.executorId().value());
            if(currentGeneration!=worker.generation().value())throw new IllegalStateException("candidate binding generation mismatch");
            // A new installation may follow reinitialization of an existing
            // binding. Its current authorized generation need not be one.
            if(!initial) {var source=receipt.closedWorkers().stream().filter(w->w.source().executorId().equals(worker.executorId())).findFirst().orElseThrow(()->new SecurityException("foreign candidate Worker"));if(worker.generation().value()!=source.source().generation().value()+1||worker.processBirthId().equals(source.source().processBirthId()))throw new IllegalStateException("candidate birth/generation mismatch");}
        }

        var stoppedFacts=ManagedStopDisposition.acceptedUpgrade(row,op,receipt,jdbc);
        ManagedWorkerObservation.rebaseStopped(row,boot.revision().value(),stoppedFacts);
        long desired=row.getDesiredRevision();var ack=new ProofAck(proof.requestId(),receipt.txId()+":"+receipt.commitRevision().value(),"COMMITTED",new ManagedProtocol.ControlFence(ManagedProtocol.Decimal.of(row.getManagerEpoch()),ManagedProtocol.Decimal.of(desired+1),receipt.commitRevision()));
        try {var stored=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(encoded);stored.set("ack",json.valueToTree(ack));encoded=json.writeValueAsString(stored);}catch(java.io.IOException invalid){throw new IllegalStateException("commit ACK encoding failed",invalid);}
        op.setPhase("COMMITTED");op.setReceipt(encoded);op.setFinishedAt(new Date());if(operations.updatePhase(op,op.getOpVersion(),"VERIFYING")!=1)throw new IllegalStateException("operation commit changed");
        row.setCommitRevision(boot.revision().value());row.setObservedRelease(op.getTargetRelease());row.setDesiredRelease(op.getTargetRelease());row.setDesiredRevision(Math.addExact(desired,1));row.setAdmissionState("CLOSED");if("STOP".equals(op.getOperationType()))row.setLifecycleState("STOPPED");service.save(row,desired);
        if(instances.compareAndSetActiveOperation(auth.tenantId(),auth.instanceId(),row.getManagerEpoch(),op.getId(),null)!=1)throw new IllegalStateException("operation release changed");return ack;
    }
    @Transactional
    public CommitAck confirmStop(InstanceAuth auth,StopProof proof) {
        RuntimeInstanceService.requireScope(auth,Scope.MANAGER);var row=service.require(auth,true);var op=operations.findByRequest(auth.tenantId(),auth.instanceId(),proof.requestId());String encoded=encodeProof(proof);
        if(op==null||!"STOP".equals(op.getOperationType()))throw new SecurityException("stop operation required");
        if("COMMITTED".equals(op.getPhase())) {if(proof.managerEpoch()==null||proof.managerEpoch().value()!=row.getManagerEpoch()||!sameCommitProof(encoded,op.getReceipt()))throw new IllegalStateException("stop replay conflict");return new CommitAck(proof.requestId(),proof.requestId(),"COMMITTED");}
        if(proof.managerEpoch()==null||proof.managerEpoch().value()!=row.getManagerEpoch()||!Objects.equals(row.getActiveOperationId(),op.getId())||!Set.of("DRAINING","VERIFYING").contains(op.getPhase()))throw new IllegalStateException("stop not drained");
        var boot=proof.actualBootRecord();if(boot==null)throw new IllegalArgumentException("stop BootRecord required");ManagedProtocol.managed("bootRecord/v1",boot);
        if(!Objects.equals(op.getTargetDigest(),proof.sourceDigest())||!Objects.equals(proof.sourceDigest(),boot.active())||boot.revision().value()!=row.getCommitRevision()||!"CLOSED".equals(boot.admissionState())||(boot.pending()!=null&&!"COMMITTED".equals(boot.pending().phase())))throw new IllegalStateException("stop boot source mismatch");
        closedWorkers(auth,op,proof.closedWorkers());String previous=op.getPhase();op.setPhase("COMMITTED");op.setReceipt(encoded);op.setFinishedAt(new Date());if(operations.updatePhase(op,op.getOpVersion(),previous)!=1)throw new IllegalStateException("stop commit changed");
        for(var closed:proof.closedWorkers())if(jdbc.update("UPDATE executor SET desired_state='STOPPED' WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND worker_generation=?",auth.tenantId(),auth.instanceId(),closed.source().executorId().value(),closed.source().generation().value())!=1)throw new IllegalStateException("retiring Worker changed");
        row.setLifecycleState("STOPPED");row.setAdmissionState("CLOSED");service.save(row);
        if(instances.compareAndSetActiveOperation(auth.tenantId(),auth.instanceId(),row.getManagerEpoch(),op.getId(),null)!=1)throw new IllegalStateException("stop release changed");return new CommitAck(proof.requestId(),proof.requestId(),"COMMITTED");
    }
    private boolean sameCommitProof(String expected,String stored) {
        try {var a=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(expected);var b=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(stored);a.remove("managerEpoch");b.remove("managerEpoch");b.remove("ack");return a.equals(b);}
        catch(java.io.IOException|ClassCastException invalid){return false;}
    }
    private ProofAck replayProofAck(RuntimeInstanceDO row,RuntimeInstanceOperationDO op) {
        try {var ack=json.treeToValue(json.readTree(op.getReceipt()).get("ack"),ProofAck.class);if(ack==null)throw new IllegalStateException("durable commit ACK missing");return new ProofAck(ack.requestId(),ack.receiptId(),ack.phase(),new ManagedProtocol.ControlFence(ManagedProtocol.Decimal.of(row.getManagerEpoch()),ack.controlFence().desiredRevision(),ack.controlFence().commitRevision()));}
        catch(java.io.IOException invalid){throw new IllegalStateException("durable commit ACK unavailable",invalid);}
    }

    private String acceptedActiveDigest(InstanceAuth auth) {
        var committed=operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId());
        return committed==null?service.manifest(service.require(auth,false)).digest():committed.getTargetDigest();
    }
    @Transactional
    public CommitAck confirmFailure(InstanceAuth auth,FailureReceipt receipt) {
        RuntimeInstanceService.requireScope(auth,Scope.MANAGER);var row=service.require(auth,true);var op=operations.findByRequest(auth.tenantId(),auth.instanceId(),receipt.requestId());if(op==null)throw new SecurityException("unknown failure operation");String encoded=encodeProof(receipt);
        if(Set.of("FAILED","ROLLED_BACK").contains(op.getPhase())) {if(receipt.managerEpoch().value()!=row.getManagerEpoch()||!sameCommitProof(encoded,op.getReceipt()))throw new IllegalStateException("failure receipt replay conflict");return new CommitAck(receipt.requestId(),receipt.requestId(),op.getPhase());}
        if("ROLLED_BACK".equals(receipt.outcome()) && "COMMITTED".equals(op.getPhase())) {
            var rollback=operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId());
            if(row.getManagerEpoch()!=receipt.managerEpoch().value()||row.getActiveOperationId()!=null||rollback==null||rollback.getId()<=op.getId()||!receipt.sourceDigest().equals(rollback.getTargetDigest())||receipt.actualBootRecord().revision().value()!=row.getCommitRevision())throw new IllegalStateException("rollback requires a new committed drain transaction");
            try {var committed=json.readTree(rollback.getReceipt()).path("receipt");if(!json.valueToTree(receipt.actualBootRecord()).equals(committed.path("actualBootRecord"))||!json.valueToTree(receipt.closedWorkers()).equals(committed.path("closedWorkers")))throw new IllegalStateException("rollback committed evidence mismatch");}catch(java.io.IOException invalid){throw new IllegalStateException("rollback committed evidence unavailable",invalid);}
            op.setPhase("ROLLED_BACK");op.setReceipt(encoded);op.setFinishedAt(new Date());if(operations.updatePhase(op,op.getOpVersion(),"COMMITTED")!=1)throw new IllegalStateException("rollback receipt changed");return new CommitAck(receipt.requestId(),receipt.requestId(),"ROLLED_BACK");
        }
        if(RuntimeWorkerLifecycleService.isWorkerOperation(op.getOperationType()))return workerLifecycle().failure(auth,receipt);
        if(row.getManagerEpoch()!=receipt.managerEpoch().value()||!Objects.equals(row.getActiveOperationId(),op.getId()))throw new IllegalStateException("stale failure receipt");
        if(receipt.sourceDigest().isEmpty()&&(row.getCommitRevision()!=0||operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId())!=null||receipt.actualBootRecord().pending()==null||!op.getTargetDigest().equals(receipt.actualBootRecord().pending().targetDigest())))throw new IllegalStateException("first-install blocked source mismatch");
        // Only proven pre-switch failure frees the operation. Post-commit rollback
        // is a NEW drain/commit transaction; unknown/timeout/half-commit stays locked.
        boolean terminal=preSwitchFailure(op.getPhase(),receipt)
                && receipt.actualBootRecord().revision().value()==row.getCommitRevision()
                && receipt.sourceDigest().equals(acceptedActiveDigest(auth));
        if(!terminal&&op.getReceipt()!=null) {
            try {var existing=json.readTree(op.getReceipt());if(existing.has("workerPreparation")){var retained=(com.fasterxml.jackson.databind.node.ObjectNode)existing;retained.set("failure",json.valueToTree(receipt));encoded=json.writeValueAsString(retained);}}
            catch(java.io.IOException invalid){throw new IllegalStateException("retained operation proof invalid",invalid);}
        }
        String previous=op.getPhase();op.setReceipt(encoded);if(terminal){op.setPhase("FAILED");op.setFinishedAt(new Date());}
        if(operations.updatePhase(op,op.getOpVersion(),previous)!=1)throw new IllegalStateException("failure adjudication changed");row.setAdmissionState("CLOSED");row.setLifecycleState("DEGRADED");service.save(row);
        if(terminal&&instances.compareAndSetActiveOperation(auth.tenantId(),auth.instanceId(),row.getManagerEpoch(),op.getId(),null)!=1)throw new IllegalStateException("failure release changed");return new CommitAck(receipt.requestId(),receipt.requestId(),terminal?"FAILED":"BLOCKED");
    }
}
