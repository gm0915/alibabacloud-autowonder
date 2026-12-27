package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol;
import com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;
import com.aliyun.autowonder.runtimeinstance.RuntimeInstanceService;
import java.time.Instant;
import java.util.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Timestamp;
import java.time.Clock;

/** Per-business-execution authority. Manager lifecycle is independent of continuing leases. */
@Service
public class ExecutionOwnershipService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ExecutionFenceVerifier verifier;
    private final ManagedExecutionGrant proofs;
    private final Clock clock;
    private final int leaseSeconds;
    @Autowired private com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService memoryContinuations;
    @Autowired private com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy providerBindings;
    @Autowired
    public ExecutionOwnershipService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            ExecutionFenceVerifier verifier, ManagedExecutionGrant proofs,
            @Value("${autowonder.runtime.execution-lease-seconds:90}") int leaseSeconds) {
        this(jdbc, transactions, verifier, proofs, Clock.systemUTC(), leaseSeconds);
    }
    ExecutionOwnershipService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            ExecutionFenceVerifier verifier, ManagedExecutionGrant proofs, Clock clock, int leaseSeconds) {
        if (leaseSeconds < 30 || leaseSeconds > 90) throw new IllegalArgumentException("execution lease must be 30..90 seconds");
        this.jdbc = jdbc; this.tx = new TransactionTemplate(transactions); this.verifier = verifier;
        this.proofs = proofs; this.clock = clock; this.leaseSeconds = leaseSeconds;
    }
    public ManagedExecutionGrant.Verified verify(ExecutionWorkerAuthFilter.WorkerPrincipal worker, ExecutionGrant grant) {
        return tx.execute(status -> verifier.verifyForCommit(worker, grant));
    }
    public void verifyTerminalReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ExecutionGrant grant) {
        tx.executeWithoutResult(status->verifier.verifyForTerminalCommit(worker,grant));
    }
    public ManagedExecutionGrant.Verified renew(ExecutionWorkerAuthFilter.WorkerPrincipal worker, ExecutionGrant grant) {
        return tx.execute(status -> {
            var verified = verifier.verifyForRenewal(worker, grant);
            var expiry = clock.instant().plusSeconds(leaseSeconds).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
            var fence = grant.fence();
            String table = fence.dispatchId() == null ? "agent_conversation_turn" : "dispatch";
            long id = fence.dispatchId() == null ? fence.conversationTurnId().value() : fence.dispatchId().value();
            int changed = jdbc.update("UPDATE " + table + " SET lease_expires_at=? WHERE tenant_id=? AND id=? AND execution_epoch=?",
                    Timestamp.from(expiry), worker.tenantId(), id, fence.executionEpoch().value());
            if (changed != 1) throw new SecurityException("stale execution owner");
            return new ManagedExecutionGrant.Verified(verified.instanceRef(),
                    proofs.issueForAdmittedLease(verified.instanceRef(), fence, verified.reservationId(), expiry), verified.reservationId(),
                    resultOriginCapsule(worker.tenantId(),fence));
        });
    }
    /** Stop intent carries the immutable current owner identity, even after its action lease expired. */
    public ExecutionFence currentFence(long tenant,Long dispatch,Long turn) {
        var row=one("SELECT * FROM "+(dispatch!=null?"dispatch":"agent_conversation_turn")+" WHERE tenant_id=? AND id=?",tenant,dispatch!=null?dispatch:turn);
        return new ExecutionFence(Decimal.of(number(row,dispatch!=null?"executor_id":"owner_executor_id",0)),
                Decimal.of(number(row,"owner_worker_generation",0)),Decimal.of(number(row,"execution_epoch",0)),
                dispatch==null?null:Decimal.of(dispatch),turn==null?null:Decimal.of(turn),Decimal.of(number(row,dispatch!=null?"attempt":"dispatch_attempt",0)));
    }
    public ManagedExecutionGrant.Verified currentGrant(long tenant,long executor,Long dispatch,Long turn) {
        var binding=one("SELECT * FROM executor WHERE tenant_id=? AND id=?",tenant,executor);
        var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(tenant,executor,number(binding,"runtime_instance_id",0),number(binding,"worker_generation",0),(String)binding.get("token_ref"));
        return tx.execute(status -> {
            lockCandidate(worker,false);
            var row=lockBusiness(tenant,dispatch,turn); var value=authority(row);
            if(value==null || value.preparation()==null) throw new IllegalStateException("execution not admitted");
            return claim(worker,value.preparation().requestId(),value.preparation().fence());
        });
    }
    private String resultOriginCapsule(long tenant,ExecutionFence fence) {
        var value=authority(one("SELECT execution_authority FROM "+(fence.dispatchId()!=null?"dispatch":"agent_conversation_turn")+" WHERE tenant_id=? AND id=? FOR UPDATE",tenant,businessId(fence)));
        return value==null?null:value.resultOriginCapsule();
    }
    public boolean hasAcceptedStop(long tenant,ExecutionFence fence) {
        var row=one("SELECT execution_authority FROM "+(fence.dispatchId()!=null?"dispatch":"agent_conversation_turn")+" WHERE tenant_id=? AND id=?",tenant,businessId(fence));
        var value=authority(row); return value!=null && value.stopReceipt()!=null && value.stopReceipt().fence().equals(fence);
    }
    public boolean isManagedBinding(long tenant,long executor) {
        var rows=jdbc.queryForList("SELECT * FROM executor WHERE tenant_id=? AND id=?",tenant,executor);
        if(rows.isEmpty()) return false;
        Object mode=rows.get(0).get("management_mode");
        if(mode==null || "legacy".equals(mode)) return false;
        if(!"managed".equals(mode)) throw new SecurityException("unknown management mode");
        verifier.requireManaged(); return true;
    }
    public void requireConversationTarget(long tenant,long turn,long conversation) {
        requireTransaction();
        var row=one("SELECT conversation_id FROM agent_conversation_turn WHERE tenant_id=? AND id=?",tenant,turn);
        if(number(row,"conversation_id",0)!=conversation) throw new SecurityException("conversation target mismatch");
    }
    public boolean preparedReferenceMatches(long tenant,long executor,Long dispatch,Long turn,String requestId) {
        if(requestId==null || requestId.length()>128 || (dispatch==null)==(turn==null)) return false;
        var row=one("SELECT execution_authority FROM "+(dispatch!=null?"dispatch":"agent_conversation_turn")+" WHERE tenant_id=? AND id=?",tenant,dispatch!=null?dispatch:turn);
        var value=authority(row);
        return value!=null && value.preparation()!=null && "PREPARED".equals(value.preparation().state())
                && value.preparation().fence().executorId().value()==executor && requestId.equals(value.preparation().requestId());
    }
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper()
            .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    private RuntimeInstanceService instances;
    @Autowired public void setRuntimeInstances(RuntimeInstanceService instances) { this.instances = instances; }
    public record WorkerUnit(String unitId, String invocationId, String bootId, String processBirthId,
                             String cgroup, List<String> childBirthIds) {
        public WorkerUnit { childBirthIds = childBirthIds == null ? List.of() : List.copyOf(childBirthIds); }
    }
    public record ExecutionScope(String reservationId,String executionRoot,String operationRef) {}
    public record Preparation(String requestId, InstanceRef instanceRef, ControlFence controlFence,
                              ExecutionFence fence, String expiresAt, String state, WorkerUnit unit, ExecutionBudget budget, ExecutionScope scope) {}
    public record PreparedAttestation(String requestId, ExecutionFence fence, ControlFence controlFence,
                                      WorkerUnit unit, ExecutionBudget budget, ExecutionScope scope) {}
    public record StopReceipt(String receiptId, ExecutionFence fence, WorkerUnit unit, String state,
                              boolean unitInactive, boolean cgroupEmpty, List<String> stoppedChildBirthIds, String observedAt, ExecutionScope scope,
                              boolean registrationsClosed, boolean streamsDrained, boolean operationsStopped, String registrationViewDigest) {}
    public record StopAttestation(ControlFence controlFence, StopReceipt receipt) {}
    private record Authority(Preparation preparation, WorkerUnit ownerUnit, String reservationId, StopReceipt stopReceipt, ExecutionScope ownerScope, String resultOriginCapsule) {}

    public com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService.ContinuationPage continuations(
            ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,String afterSnapshotId) {
        if(afterSnapshotId==null || !afterSnapshotId.matches("0|[1-9][0-9]{0,18}"))throw new IllegalArgumentException("invalid continuation cursor");
        long after=Long.parseLong(afterSnapshotId);var origin=proofs.verifyResultOrigin(capsule);
        if(origin.fence().dispatchId()==null)throw new IllegalArgumentException("dispatch continuation required");
        var result=new java.util.concurrent.atomic.AtomicReference<com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService.ContinuationPage>();
        verifier.executeOriginReadback(worker,capsule,origin.fence().dispatchId().value(),()->result.set(memoryContinuations.readback(origin,after)));
        return result.get();
    }

    /** Exact current-generation original authority lookup for a lost local assignment; receipt reads only. */
    public com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService.ContinuationPage continuations(
            ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,String afterSnapshotId,ExecutionFence fence,String originSha256) {
        if(capsule!=null) {
            if(fence!=null || originSha256!=null)throw new IllegalArgumentException("ambiguous continuation origin");
            return continuations(worker,capsule,afterSnapshotId);
        }
        ManagedProtocol.managed("executionFence/v1",fence);
        if(fence.dispatchId()==null || fence.executorId().value()!=worker.executorId() || fence.workerGeneration().value()!=worker.generation()
                || originSha256==null || !originSha256.matches("[a-f0-9]{64}"))throw new SecurityException("original continuation identity required");
        return tx.execute(status->{
            verifier.lockSubjectPrefix(worker.tenantId(),fence);
            var retiredRuntime = retiredQcaRuntime(worker);
            var rows=jdbc.queryForList("SELECT execution_authority FROM dispatch WHERE tenant_id=? AND id=? AND executor_id=? AND owner_worker_generation=? AND execution_epoch=? AND attempt=? AND is_deleted=0 FOR UPDATE",
                    worker.tenantId(),fence.dispatchId().value(),worker.executorId(),worker.generation(),fence.executionEpoch().value(),fence.attempt().value());
            if(rows.size()!=1)throw new SecurityException("original continuation owner unavailable");
            try {
                String original=json.readTree(Objects.toString(rows.getFirst().get("execution_authority"),"{}")).path("resultOriginCapsule").asText();
                var origin=proofs.verifyResultOrigin(original);
                if(!origin.fence().equals(fence) || origin.instanceRef().runtimeInstanceId().value()!=worker.instanceId()
                        || origin.instanceRef().tenantId().value()!=worker.tenantId() || !ManagedGenerationReceiptVerifier.sha(original).equals(originSha256))
                    throw new SecurityException("original continuation digest mismatch");
                if (retiredRuntime != null) {
                    if (origin.instanceRef().workspaceId().value() != worker.tenantId()
                            || !Objects.equals(origin.instanceRef().installationId(), retiredRuntime.get("installation_id"))
                            || !observesStoppedPredecessor(json, origin.instanceRef(), fence, Objects.toString(rows.getFirst().get("execution_authority"))))
                        throw new SecurityException("accepted original QCA stop required");
                    if (afterSnapshotId == null || !afterSnapshotId.matches("0|[1-9][0-9]{0,18}"))
                        throw new IllegalArgumentException("invalid continuation cursor");
                    return memoryContinuations.readback(origin, Long.parseLong(afterSnapshotId));
                }
                return continuations(worker,original,afterSnapshotId);
            } catch(java.io.IOException invalid){throw new SecurityException("original continuation unavailable",invalid);}
        });
    }

    // A retired binding can read only its exact accepted-stop lineage; it receives no execution grant.
    private Map<String,Object> retiredQcaRuntime(ExecutionWorkerAuthFilter.WorkerPrincipal worker) {
        var runtime = one("SELECT installation_id,lifecycle_state FROM runtime_instance WHERE workspace_id=? AND id=? FOR SHARE",
                worker.tenantId(), worker.instanceId());
        var binding = one("SELECT management_mode,provider_id,runtime_instance_id,worker_generation,token_ref,is_deleted FROM executor WHERE tenant_id=? AND id=? FOR SHARE",
                worker.tenantId(), worker.executorId());
        if (number(binding, "is_deleted", 0) == 0) return null;
        verifier.requireManaged();
        if (number(binding, "is_deleted", 0) != 1 || !"managed".equals(binding.get("management_mode"))
                || !"qca".equals(binding.get("provider_id")) || number(binding, "runtime_instance_id", 0) != worker.instanceId()
                || number(binding, "worker_generation", 0) != worker.generation()
                || !Objects.equals(binding.get("token_ref"), worker.tokenRef()))
            throw new SecurityException("retired original QCA binding required");
        if ("DELETED".equals(runtime.get("lifecycle_state"))) throw new SecurityException("retired Runtime unavailable");
        return runtime;
    }

    /** Server candidate only; this grants no execution authority and performs no network I/O. */
    public Preparation prepare(ExecutionWorkerAuthFilter.WorkerPrincipal worker, Long dispatchId, Long turnId, int attempt) {
        if ((dispatchId == null) == (turnId == null) || attempt <= 0) throw new IllegalArgumentException("invalid preparation target");
        return tx.execute(status -> {
            var runtime = lockCandidate(worker, true, dispatchId, turnId);
            var row = lockBusiness(worker.tenantId(), dispatchId, turnId);
            requireAttempt(row, dispatchId != null, attempt);
            var binding=one("SELECT agent_id FROM executor WHERE tenant_id=? AND id=?",worker.tenantId(),worker.executorId());
            long agent=dispatchId!=null?number(row,"agent_id",0):number(one("SELECT agent_id FROM agent_conversation WHERE tenant_id=? AND id=?",worker.tenantId(),row.get("conversation_id")),"agent_id",0);
            if(agent<=0 || number(binding,"agent_id",0)!=agent) throw new SecurityException("execution agent binding mismatch");
            var authority = authority(row);
            long prior = number(row, "execution_epoch", 0);
            if (prior > 0 && (authority == null || authority.stopReceipt() == null)) throw new IllegalStateException("prior execution stop unproven");
            if (prior == 0 && !(dispatchId != null ? "PACKAGING" : "PROCESSING").equals(row.get("status"))) throw new IllegalStateException("business not prepared");
            if (prior == Long.MAX_VALUE) throw new IllegalStateException("execution epoch exhausted");
            var ref = new InstanceRef((String) runtime.get("installation_id"), Decimal.of(worker.instanceId()), Decimal.of(worker.tenantId()), Decimal.of(worker.tenantId()));
            var control = control(runtime);
            var fence = new ExecutionFence(Decimal.of(worker.executorId()), Decimal.of(worker.generation()), Decimal.of(prior + 1),
                    dispatchId == null ? null : Decimal.of(dispatchId), turnId == null ? null : Decimal.of(turnId), Decimal.of(attempt));
            if (authority != null && authority.preparation() != null) {
                var old = authority.preparation();
                if (old.fence().equals(fence) && old.controlFence().equals(control)
                        && Instant.parse(old.expiresAt()).isAfter(clock.instant()) && !"CONSUMED".equals(old.state())) return old;
            }
            var prep = new Preparation(UUID.randomUUID().toString(), ref, control, fence,
                    clock.instant().plusSeconds(30).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString(), "REQUESTED", null, null, null);
            saveAuthority(worker.tenantId(), fence, new Authority(prep, authority == null ? null : authority.ownerUnit(),
                    authority == null ? null : authority.reservationId(), authority == null ? null : authority.stopReceipt(), authority == null ? null : authority.ownerScope(), authority == null ? null : authority.resultOriginCapsule()));
            return prep;
        });
    }
    /** Only current, revalidated Manager control authorization can attest local durable readiness. */
    public void attestPrepared(InstanceAuth manager, PreparedAttestation request) {
        if(request==null) throw new IllegalArgumentException("preparation required");
        tx.executeWithoutResult(status -> {
            requireManager(manager, request.controlFence());
            ManagedProtocol.managed("executionFence/v1", request.fence());
            ManagedProtocol.managed("executionBudget/v1", request.budget());
            validateUnit(request.unit());
            if(request.scope()==null || !Objects.equals(request.scope().reservationId(),request.budget().reservationId())
                    || !request.budget().privateRoots().contains(request.scope().executionRoot())
                    || request.scope().operationRef()==null || request.scope().operationRef().isBlank() || request.scope().operationRef().length()>256) throw new IllegalArgumentException("invalid execution scope");
            var worker = workerForManager(manager, request.fence());
            var runtime = lockCandidate(worker, true, id(request.fence().dispatchId()), id(request.fence().conversationTurnId()));
            var row = lockBusiness(manager.tenantId(), id(request.fence().dispatchId()), id(request.fence().conversationTurnId()));
            var authority = authority(row); var prep = requirePreparation(authority, request.requestId(), request.fence());
            if (!prep.controlFence().equals(request.controlFence()) || !prep.controlFence().equals(control(runtime))
                    || !prep.instanceRef().equals(request.budget().instanceRef())
                    || !request.fence().executorId().equals(request.budget().executorId())
                    || !request.fence().workerGeneration().equals(request.budget().workerGeneration())
                    || !request.fence().executionEpoch().equals(request.budget().executionEpoch())) throw new SecurityException("preparation scope mismatch");
            var prepared = new Preparation(prep.requestId(), prep.instanceRef(), prep.controlFence(), prep.fence(), prep.expiresAt(), "PREPARED", request.unit(), request.budget(), request.scope());
            if ("PREPARED".equals(prep.state()) || "CONSUMED".equals(prep.state())) {
                if (!Objects.equals(prep.unit(), request.unit()) || !Objects.equals(prep.budget(), request.budget()) || !Objects.equals(prep.scope(),request.scope())) throw new IllegalStateException("preparation replay conflict");
                return;
            }
            if (!"REQUESTED".equals(prep.state()) || !Instant.parse(prep.expiresAt()).isAfter(clock.instant())) throw new IllegalStateException("preparation retired");
            saveAuthority(manager.tenantId(), request.fence(), new Authority(prepared, authority.ownerUnit(), authority.reservationId(), authority.stopReceipt(),authority.ownerScope(),authority.resultOriginCapsule()));
        });
    }
    /** Conversation GET_LOCK -> original workflow eligibility prefix -> ownership suffix.
     * No network send or wait occurs here; the caller sends only after this transaction returns. */
    public boolean admitConversation(com.aliyun.autowonder.websocket.ManagedAdmissionCoordinator.Prepared prepared,
                                     java.util.function.BooleanSupplier eligible) {
        var worker=prepared.worker(); var fence=prepared.preparation().fence();
        if(fence.conversationTurnId()==null) throw new IllegalArgumentException("conversation target required");
        return Boolean.TRUE.equals(tx.execute(status -> {
            var turn=one("SELECT conversation_id FROM agent_conversation_turn WHERE tenant_id=? AND id=?",worker.tenantId(),fence.conversationTurnId().value());
            String name="agent-conversation:"+worker.tenantId()+":"+turn.get("conversation_id");
            if(!Integer.valueOf(1).equals(jdbc.queryForObject("SELECT GET_LOCK(?,5)",Integer.class,name))) throw new IllegalStateException("conversation lock busy");
            TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void afterCompletion(int completion) { jdbc.queryForObject("SELECT RELEASE_LOCK(?)",Integer.class,name); }
            });
            var conv=one("SELECT executor_id FROM agent_conversation WHERE tenant_id=? AND id=?",worker.tenantId(),turn.get("conversation_id"));
            if(number(conv,"executor_id",0)!=worker.executorId() || !eligible.getAsBoolean()) return false;
            consumePrepared(worker,prepared.preparation().requestId(),fence);
            return true;
        }));
    }
    /** Existing bounded recovery scans may retry an unowned/stopped managed turn without a new business attempt. */
    public boolean mayPrepareTurn(long tenant,long turn) {
        var row=one("SELECT execution_epoch,execution_authority FROM agent_conversation_turn WHERE tenant_id=? AND id=?",tenant,turn);
        var value=authority(row);
        return number(row,"execution_epoch",0)==0 || value!=null && value.stopReceipt()!=null;
    }
    public boolean lockAcceptedStopForCommit(long tenant,Long dispatch,Long turn) {
        requireTransaction();
        String table=dispatch!=null?"dispatch":"agent_conversation_turn";
        String owner=dispatch!=null?"executor_id":"owner_executor_id";
        var initial=one("SELECT "+owner+" AS owner_id FROM "+table+" WHERE tenant_id=? AND id=?",tenant,dispatch!=null?dispatch:turn);
        var binding=one("SELECT runtime_instance_id FROM executor WHERE tenant_id=? AND id=?",tenant,initial.get("owner_id"));
        jdbc.queryForList("SELECT id FROM runtime_instance WHERE workspace_id=? AND id=? FOR SHARE",tenant,binding.get("runtime_instance_id"));
        jdbc.queryForList("SELECT id FROM executor WHERE tenant_id=? AND id=? FOR SHARE",tenant,initial.get("owner_id"));
        var current=one("SELECT * FROM "+table+" WHERE tenant_id=? AND id=? FOR UPDATE",tenant,dispatch!=null?dispatch:turn);
        return acceptedStop(current);
    }
    /** A successor's inventory can recover lost storage only after the exact predecessor has stopped. */
    public boolean lockStoppedPredecessor(long tenant, long executor, long dispatch, long generation) {
        requireTransaction();
        var binding = one("SELECT worker_generation,management_mode,is_deleted FROM executor WHERE tenant_id=? AND id=? FOR SHARE", tenant, executor);
        if (!"managed".equals(binding.get("management_mode")) || number(binding,"is_deleted",1) != 0
                || number(binding,"worker_generation",0) != generation) return false;
        var row = lockBusiness(tenant, dispatch, null);
        var value = authority(row);
        if (value == null || value.stopReceipt() == null) return false;
        var fence = value.stopReceipt().fence();
        // A concurrent local transfer has its own preparation for the same business attempt.
        if (value.preparation() == null || !"CONSUMED".equals(value.preparation().state())
                || !fence.equals(value.preparation().fence())) return false;
        return fence.dispatchId() != null && fence.dispatchId().value() == dispatch
                && fence.executorId().value() == executor && number(row,"executor_id",0) == executor
                && fence.attempt().value() == number(row,"attempt",0)
                && fence.executionEpoch().value() == number(row,"execution_epoch",0)
                && fence.workerGeneration().value() == number(row,"owner_worker_generation",0)
                && fence.workerGeneration().value() < generation;
    }
    public boolean hasAcceptedStop(long tenant,Long dispatch,Long turn) {
        var row=one("SELECT * FROM "+(dispatch!=null?"dispatch":"agent_conversation_turn")+" WHERE tenant_id=? AND id=?",tenant,dispatch!=null?dispatch:turn);
        return acceptedStop(row);
    }
    private boolean acceptedStop(Map<String,Object> row) {
        var value=authority(row);
        return value!=null && value.stopReceipt()!=null
                && value.stopReceipt().fence().executionEpoch().value()==number(row,"execution_epoch",0)
                && value.stopReceipt().fence().workerGeneration().value()==number(row,"owner_worker_generation",0);
    }
    /** Joins the existing short admission transaction; caller retains PACKAGING CAS and send boundary. */
    public static final class AdmissionLost extends IllegalStateException { public AdmissionLost() { super("admission already moved"); } }
    public void consumePrepared(ExecutionWorkerAuthFilter.WorkerPrincipal worker, String requestId, ExecutionFence fence) {
        requireTransaction();
        var runtime = lockCandidate(worker, true, id(fence.dispatchId()), id(fence.conversationTurnId()));
        var row = lockBusiness(worker.tenantId(), id(fence.dispatchId()), id(fence.conversationTurnId()));
        if(!(fence.dispatchId()!=null?"PACKAGING":"PROCESSING").equals(row.get("status"))
                || number(row,"execution_epoch",0)>=fence.executionEpoch().value()) throw new AdmissionLost();
        requireAttempt(row, fence.dispatchId() != null, fence.attempt().value());
        var old = authority(row); var prep = requirePreparation(old, requestId, fence);
        if (!"PREPARED".equals(prep.state()) || !control(runtime).equals(prep.controlFence())
                || !Instant.parse(prep.expiresAt()).isAfter(clock.instant())
                || (number(row,"execution_epoch",0) != 0 && (old.stopReceipt()==null || old.stopReceipt().fence().executionEpoch().value()!=number(row,"execution_epoch",0)))
                || fence.executionEpoch().value()!=number(row,"execution_epoch",0)+1
                || !(fence.dispatchId() != null ? "PACKAGING" : "PROCESSING").equals(row.get("status"))) throw new IllegalStateException("admission no longer eligible");
        writeOwner(worker, fence, prep);
    }
    /** Only positive locked business decisions may produce the private non-retryable recovery code. */
    public static final class RecoveryClaimRejected extends IllegalStateException {
        private RecoveryClaimRejected(){super("original recovery claim is no longer current");}
    }
    public record RecoveryPreparation(Preparation preparation,String stopReceiptId) {}
    /** Canonical local recovery keeps the business attempt and consumes only an accepted predecessor stop. */
    public RecoveryPreparation prepareRecovery(ExecutionWorkerAuthFilter.WorkerPrincipal worker,long dispatch,int attempt) {
        if(dispatch<=0 || attempt<=0)throw new IllegalArgumentException("invalid recovery target");
        return tx.execute(status->{
            var probe=new ExecutionFence(Decimal.of(worker.executorId()),Decimal.of(worker.generation()),Decimal.of(1),Decimal.of(dispatch),null,Decimal.of(attempt));
            verifier.lockSubjectPrefix(worker.tenantId(),probe);
            // Authenticate the current binding before classifying any business fact. OPEN/config
            // readiness remains a separate retryable admission condition below.
            lockCandidate(worker,false);
            var row=one("SELECT * FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",worker.tenantId(),dispatch);
            long owner=number(row,"executor_id",0),actualAttempt=number(row,"attempt",0);
            if(owner>0 && owner!=worker.executorId() || actualAttempt>0 && actualAttempt!=attempt
                    || number(row,"is_deleted",0)!=0 || Set.of("SUCCEEDED","FAILED","TIMEOUT","CANCELED").contains(Objects.toString(row.get("status"),""))
                    || verifier.businessFencedForCommit(worker.tenantId(),probe))throw new RecoveryClaimRejected();
            if(owner!=worker.executorId() || actualAttempt!=attempt || number(row,"execution_epoch",0)<=0 || number(row,"owner_worker_generation",0)<=0)
                throw new SecurityException("original recovery owner unavailable");
            var original=new ExecutionFence(Decimal.of(worker.executorId()),Decimal.of(number(row,"owner_worker_generation",0)),Decimal.of(number(row,"execution_epoch",0)),Decimal.of(dispatch),null,Decimal.of(attempt));
            lockCandidate(worker,true,dispatch,null);
            if(!Set.of("DISPATCHED","ACKED","RUNNING").contains(Objects.toString(row.get("status"),"")))
                throw new IllegalStateException("original business no longer recoverable");
            var current=authority(row);
            if(current!=null && current.preparation()!=null && "CONSUMED".equals(current.preparation().state())
                    && current.preparation().fence().workerGeneration().value()==worker.generation()
                    && current.preparation().fence().executionEpoch().value()==number(row,"execution_epoch",0))
                return new RecoveryPreparation(current.preparation(),null);
            if(number(row,"owner_worker_generation",0)>=worker.generation() || !hasOriginalStop(current,original))throw new SecurityException("accepted original stop required for recovery");
            var prepared=prepare(worker,dispatch,null,attempt);
            return new RecoveryPreparation(prepared,current.stopReceipt().receiptId());
        });
    }
    private static boolean hasOriginalStop(Authority value, ExecutionFence original) {
        return value != null && value.stopReceipt() != null && original.equals(value.stopReceipt().fence());
    }

    private static boolean completeStopReceipt(StopReceipt receipt) {
        return receipt.receiptId() != null && !receipt.receiptId().isBlank() && receipt.receiptId().length() <= 128
                && "CONFIRMED_STOPPED".equals(receipt.state()) && receipt.registrationsClosed()
                && receipt.streamsDrained() && receipt.operationsStopped() && receipt.stoppedChildBirthIds() != null
                && receipt.stoppedChildBirthIds().size() <= 50 && receipt.stoppedChildBirthIds().containsAll(receipt.unit().childBirthIds())
                && receipt.registrationViewDigest() != null && receipt.registrationViewDigest().matches("[a-f0-9]{64}");
    }

    /** Read-only inventory evidence before recovery can prepare or transfer the original dispatch. */
    public static boolean observesStoppedPredecessor(com.fasterxml.jackson.databind.ObjectMapper json, InstanceRef instance,
            ExecutionFence original, String storedAuthority) throws java.io.IOException {
        if (storedAuthority == null) return false;
        var value = json.readValue(storedAuthority, Authority.class);
        if (!hasOriginalStop(value, original) || value.preparation() == null
                || !instance.equals(value.preparation().instanceRef())
                || !Set.of("REQUESTED","PREPARED","CONSUMED").contains(value.preparation().state())) return false;
        var prepared = value.preparation().fence();
        if (prepared == null || !Objects.equals(original.dispatchId(),prepared.dispatchId())
                || prepared.conversationTurnId() != null || !original.executorId().equals(prepared.executorId())
                || !original.attempt().equals(prepared.attempt())) return false;
        var receipt = value.stopReceipt();
        // Only a previously accepted stop can explain a local capsule without a current reservation.
        validateUnit(receipt.unit());
        parseObservedAt(receipt.observedAt());
        return completeStopReceipt(receipt)
                && value.ownerUnit() != null && value.ownerUnit().equals(receipt.unit())
                && value.ownerScope() != null && value.ownerScope().equals(receipt.scope())
                && value.reservationId() != null && value.reservationId().equals(value.ownerScope().reservationId());
    }

    public ManagedExecutionGrant.Verified claim(ExecutionWorkerAuthFilter.WorkerPrincipal worker, String requestId, ExecutionFence fence) {
        return tx.execute(status -> {
            lockCandidate(worker, false);
            var row = lockBusiness(worker.tenantId(), id(fence.dispatchId()), id(fence.conversationTurnId()));
            var authority = authority(row); var prep = requirePreparation(authority, requestId, fence);
            if (!"CONSUMED".equals(prep.state())) throw new IllegalStateException("execution not admitted");
            var expiry = ((Timestamp) row.get("lease_expires_at")).toInstant();
            if(!expiry.isAfter(clock.instant())) {
                // Lost claim/transfer replies may outlive the lease. Only the exact durable
                // CONSUMED preparation/current owner can reclaim its same fence, never retag it.
                expiry=clock.instant().plusSeconds(leaseSeconds).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
                String table=fence.dispatchId()!=null?"dispatch":"agent_conversation_turn";
                String owner=fence.dispatchId()!=null?"executor_id":"owner_executor_id";
                if(jdbc.update("UPDATE "+table+" SET lease_expires_at=? WHERE tenant_id=? AND id=? AND "+owner+"=? AND owner_worker_generation=? AND execution_epoch=?",Timestamp.from(expiry),worker.tenantId(),businessId(fence),worker.executorId(),worker.generation(),fence.executionEpoch().value())!=1)
                    throw new SecurityException("recovery owner changed");
            }
            var grant = proofs.issueForAdmittedLease(prep.instanceRef(), fence, authority.reservationId(), expiry);
            var verified=verifier.verifyForCommit(worker, grant);
            return new ManagedExecutionGrant.Verified(verified.instanceRef(),verified.grant(),verified.reservationId(),authority.resultOriginCapsule());
        });
    }
    public record PausedCheckpointRequest(ControlFence controlFence, ExecutionFence fence, Decimal checkpointSeq, String sha256) {}

    CheckpointDownloadLink confirmedPauseLink(InstanceAuth manager, PausedCheckpointRequest request,
            DispatchCheckpointService checkpoints) {
        if (request == null || request.checkpointSeq() == null || request.checkpointSeq().value() < 1
                || request.sha256() == null || !request.sha256().matches("sha256:[a-f0-9]{64}"))
            throw new IllegalArgumentException("exact pause checkpoint required");
        var fence = request.fence();
        ManagedProtocol.managed("executionFence/v1", fence);
        if (fence.dispatchId() == null) throw new IllegalArgumentException("dispatch required");
        var archive = tx.execute(status -> {
            var instance = requireManager(manager, request.controlFence());
            if (manager.previousManager()) throw new SecurityException("current Manager required");
            workerForManager(manager, fence);
            var row = lockBusiness(manager.tenantId(), fence.dispatchId().value(), null);
            var old = authority(row);
            var ref = new InstanceRef(instance.getInstallationId(), Decimal.of(manager.instanceId()),
                    Decimal.of(manager.tenantId()), Decimal.of(manager.workspaceId()));
            boolean paused = "PAUSED".equals(row.get("status")) ||
                    ("CANCELED".equals(row.get("status")) && "MANUAL_CONTINUE".equals(row.get("error")));
            if (!paused || old == null || old.preparation() == null || old.ownerUnit() == null
                    || !ref.equals(old.preparation().instanceRef()) || !fence.equals(old.preparation().fence())
                    || number(row, "execution_epoch", 0) != fence.executionEpoch().value()
                    || number(row, "owner_worker_generation", 0) != fence.workerGeneration().value()
                    || number(row, "executor_id", 0) != fence.executorId().value())
                throw new SecurityException("confirmed original pause owner required");
            requireAttempt(row, true, fence.attempt().value());
            return checkpoints.confirmedPauseArchive(manager.tenantId(), number(row,"workitem_id",0),
                    fence.executorId().value(), fence.dispatchId().value(), request.checkpointSeq().value(), request.sha256());
        });
        return checkpoints.signRecordedCheckpoint(archive);
    }

    public void attestStopped(InstanceAuth manager, StopAttestation request) {
        if(request==null || request.receipt()==null) throw new IllegalArgumentException("stop receipt required");
        tx.executeWithoutResult(status -> {
            var instance = requireManager(manager, request.controlFence());
            var receipt = request.receipt(); ManagedProtocol.managed("executionFence/v1", receipt.fence()); validateUnit(receipt.unit());
            if (!completeStopReceipt(receipt) || parseObservedAt(receipt.observedAt()).isAfter(clock.instant().plusSeconds(5)))
                throw new IllegalArgumentException("incomplete stop receipt");
            workerForManager(manager, receipt.fence()); // Current Manager may prove a prior generation stopped; exact persisted owner is checked below.
            var row = lockBusiness(manager.tenantId(), id(receipt.fence().dispatchId()), id(receipt.fence().conversationTurnId()));
            var old = authority(row);
            if (old == null || !Objects.equals(old.ownerUnit(), receipt.unit()) || !Objects.equals(old.ownerScope(),receipt.scope()) || number(row,"execution_epoch",0) != receipt.fence().executionEpoch().value()
                    || number(row,"owner_worker_generation",0) != receipt.fence().workerGeneration().value()
                    || !matchesStopOwner(manager, instance.getInstallationId(), row, old, receipt.fence())) throw new SecurityException("stop identity mismatch");
            requireAttempt(row, receipt.fence().dispatchId() != null, receipt.fence().attempt().value());
            if (old.stopReceipt() != null && !old.stopReceipt().equals(receipt)) throw new IllegalStateException("stop receipt replay conflict");
            saveAuthority(manager.tenantId(), receipt.fence(), new Authority(old.preparation(), old.ownerUnit(), old.reservationId(), receipt, old.ownerScope(), old.resultOriginCapsule()));
            if (receipt.fence().dispatchId() != null && "WORKITEM".equals(row.get("source_type")))
                new ManagedExternalOperationOwnerStore(jdbc).acceptedStop(manager, number(row,"workitem_id",0), receipt);
            if(memoryContinuations!=null && receipt.fence().dispatchId()!=null)
                memoryContinuations.acceptedStop(manager,number(row,"agent_id",0),receipt);
        });
    }
    private boolean matchesStopOwner(InstanceAuth manager, String installation, Map<String,Object> row,
                                     Authority authority, ExecutionFence fence) {
        String ownerColumn = fence.dispatchId() == null ? "owner_executor_id" : "executor_id";
        if (number(row, ownerColumn, 0) == fence.executorId().value()) return true;
        // A committed failover releases the scheduler's executor before the Manager can attest closure.
        if (fence.dispatchId() == null || row.get(ownerColumn) != null || !"PENDING".equals(row.get("status")))
            return false;
        var prep = authority.preparation();
        if (prep == null || !"CONSUMED".equals(prep.state()) || !fence.equals(prep.fence())) return false;
        var origin = proofs.verifyResultOrigin(authority.resultOriginCapsule());
        var managerInstance = new InstanceRef(installation, Decimal.of(manager.instanceId()),
                Decimal.of(manager.tenantId()), Decimal.of(manager.workspaceId()));
        if (!managerInstance.equals(prep.instanceRef()) || !managerInstance.equals(origin.instanceRef())
                || !fence.equals(origin.fence()) || !Objects.equals(authority.ownerScope(), origin.executionScope()))
            return false;
        var categories = jdbc.queryForList(
                "SELECT failure_category FROM dispatch_result_decision WHERE tenant_id=? AND dispatch_id=? "
                + "AND executor_id=? AND disposition='ACCEPTED' AND managed_origin=CAST(? AS JSON) LIMIT 2", String.class,
                manager.tenantId(), fence.dispatchId().value(), fence.executorId().value(), DispatchResultStore.encodeOrigin(origin));
        return categories.size() == 1 && DispatchService.isExecutorFailureCategory(categories.get(0));
    }

    public ManagedExecutionGrant.Verified transfer(ExecutionWorkerAuthFilter.WorkerPrincipal worker, String requestId, ExecutionFence fence, String receiptId) {
        return tx.execute(status -> {
            verifier.lockSubjectPrefix(worker.tenantId(),fence);
            var runtime = lockCandidate(worker, true, id(fence.dispatchId()), id(fence.conversationTurnId()));
            var row = lockBusiness(worker.tenantId(), id(fence.dispatchId()), id(fence.conversationTurnId()));
            verifier.verifyBusinessForCommit(worker.tenantId(),fence);
            var old = authority(row); var prep = requirePreparation(old,requestId,fence);
            if("CONSUMED".equals(prep.state()) && number(row,"execution_epoch",0)==fence.executionEpoch().value()
                    && number(row,"owner_worker_generation",0)==worker.generation())return claim(worker,requestId,fence);
            var stop = old.stopReceipt();
            if (stop == null || !Objects.equals(stop.receiptId(),receiptId)
                    || stop.fence().executionEpoch().value() != number(row,"execution_epoch",0)
                    || stop.fence().workerGeneration().value() != number(row,"owner_worker_generation",0)
                    || stop.fence().executionEpoch().value()+1 != fence.executionEpoch().value()
                    || !Objects.equals(stop.unit(),old.ownerUnit())) throw new SecurityException("accepted predecessor stop required");
            requireAttempt(row,fence.dispatchId()!=null,fence.attempt().value());
            if (!"PREPARED".equals(prep.state()) || !control(runtime).equals(prep.controlFence())
                    || !Instant.parse(prep.expiresAt()).isAfter(clock.instant())) throw new IllegalStateException("replacement admission retired");
            writeOwner(worker,fence,prep);
            return claim(worker,requestId,fence);
        });
    }
    private void writeOwner(ExecutionWorkerAuthFilter.WorkerPrincipal worker, ExecutionFence fence, Preparation prep) {
        if (worker.executorId() != fence.executorId().value() || worker.generation() != fence.workerGeneration().value()) throw new SecurityException("candidate mismatch");
        var consumed = new Preparation(prep.requestId(), prep.instanceRef(), prep.controlFence(), prep.fence(), prep.expiresAt(), "CONSUMED", prep.unit(), prep.budget(),prep.scope());
        var binding=one("SELECT provider_id,config_version,observed_config_version FROM executor WHERE tenant_id=? AND id=?",worker.tenantId(),worker.executorId());
        if(providerBindings!=null) {
            var identityRow=one("SELECT provider_identity FROM executor WHERE tenant_id=? AND id=?",worker.tenantId(),worker.executorId());
            try { binding.put("providerIdentity",identityRow.get("provider_identity")==null?null:json.readTree(identityRow.get("provider_identity").toString())); }
            catch(java.io.IOException invalid) { throw new IllegalStateException("provider identity unavailable",invalid); }
            if(fence.conversationTurnId()!=null) {
                var conversation=one("SELECT c.cli_session_ref,c.agent_version_id FROM agent_conversation c JOIN agent_conversation_turn t ON t.tenant_id=c.tenant_id AND t.conversation_id=c.id WHERE c.tenant_id=? AND t.id=?",worker.tenantId(),fence.conversationTurnId().value());
                binding.put("cliSessionRef",conversation.get("cli_session_ref"));
                binding.put("agentVersionId",conversation.get("agent_version_id"));
            }
        }
        String providerSnapshot=null;
        if(fence.conversationTurnId()!=null) {
            // The owner row is already locked by admission/transfer. A later native status
            // changes the live conversation reference, never this turn's admitted inputs.
            var turn=one("SELECT provider_config_snapshot FROM agent_conversation_turn WHERE tenant_id=? AND id=?",worker.tenantId(),fence.conversationTurnId().value());
            if(turn.get("provider_config_snapshot")!=null) {
                providerSnapshot=turn.get("provider_config_snapshot").toString();
                Map<String,Object> original;
                try { original=json.readValue(providerSnapshot,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {}); }
                catch(java.io.IOException invalid) { throw new IllegalStateException("original provider snapshot unavailable",invalid); }
                if(original==null || !(original.get("config_version") instanceof Number revision) || revision.longValue()<=0
                        || !Objects.equals(original.get("provider_id"),binding.get("provider_id"))
                        || providerBindings!=null && !json.valueToTree(original.get("providerIdentity")).equals(json.valueToTree(binding.get("providerIdentity"))))
                    throw new com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy.SessionIdentityMismatch();
                binding=original;
            }
        }
        if(providerSnapshot==null) {
            try { providerSnapshot=json.writeValueAsString(binding); } catch(java.io.IOException invalid) { throw new IllegalStateException("provider snapshot unavailable",invalid); }
        }
        Decimal round=null; String snapshotHash=null;
        if(fence.dispatchId()!=null) {
            var snapshots=jdbc.queryForList("SELECT delivery_round_id,snapshot_sha256 FROM dispatch_workflow_snapshot WHERE tenant_id=? AND dispatch_id=?",worker.tenantId(),fence.dispatchId().value());
            if(!snapshots.isEmpty()) { round=Decimal.of(((Number)snapshots.get(0).get("delivery_round_id")).longValue()); snapshotHash=(String)snapshots.get(0).get("snapshot_sha256"); }
        }
        String providerHash;
        try { providerHash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(new java.util.TreeMap<>(binding)))); }
        catch(java.security.GeneralSecurityException | java.io.IOException invalid) { throw new IllegalStateException("provider origin unavailable",invalid); }
        String capsule=proofs.issueResultOrigin(new ManagedResultOrigin(prep.instanceRef(),fence,prep.scope(),round,snapshotHash,providerHash));
        String table = fence.dispatchId() != null ? "dispatch" : "agent_conversation_turn";
        String owner = fence.dispatchId() != null ? "executor_id" : "owner_executor_id";
        jdbc.update("UPDATE " + table + " SET " + owner + "=?,execution_epoch=?,owner_worker_generation=?,lease_expires_at=?,execution_authority=?,provider_config_snapshot=? WHERE tenant_id=? AND id=?",
                worker.executorId(), fence.executionEpoch().value(), worker.generation(), Timestamp.from(clock.instant().plusSeconds(leaseSeconds).truncatedTo(java.time.temporal.ChronoUnit.MILLIS)),
                encode(new Authority(consumed, prep.unit(), prep.budget().reservationId(), null, prep.scope(),capsule)),providerSnapshot, worker.tenantId(), businessId(fence));
    }
    private Map<String,Object> lockCandidate(ExecutionWorkerAuthFilter.WorkerPrincipal worker, boolean admission) {
        return lockCandidate(worker,admission,null,null);
    }
    private Map<String,Object> lockCandidate(ExecutionWorkerAuthFilter.WorkerPrincipal worker, boolean admission,Long dispatch,Long turn) {
        verifier.requireManaged();
        var runtime = one("SELECT * FROM runtime_instance WHERE workspace_id=? AND id=? " + (admission ? "FOR UPDATE" : "FOR SHARE"), worker.tenantId(), worker.instanceId());
        var binding = one("SELECT * FROM executor WHERE tenant_id=? AND id=? " + (admission ? "FOR UPDATE" : "FOR SHARE"), worker.tenantId(), worker.executorId());
        if (!"managed".equals(binding.get("management_mode")) || number(binding,"is_deleted",1) != 0
                || number(binding,"runtime_instance_id",0) != worker.instanceId() || number(binding,"worker_generation",0) != worker.generation()
                || !Objects.equals(binding.get("token_ref"), worker.tokenRef())) throw new SecurityException("Worker binding changed");
        if (admission && (number(runtime,"observed_revision",-1)!=number(runtime,"desired_revision",0)
                || number(binding,"config_version",0)<=0
                || number(binding,"observed_config_version",-1)!=number(binding,"config_version",0)
                || !"OPEN".equals(runtime.get("admission_state")) || !"READY".equals(runtime.get("lifecycle_state"))
                || !("READY".equals(binding.get("desired_state")) || "NO_NEW_ASSIGNMENTS".equals(binding.get("desired_state")) && originalContinuation(worker,dispatch,turn)))) throw new IllegalStateException("managed admission closed");
        return runtime;
    }
    /** Binding retirement blocks first assignment. Only an original owned operation or an
     * established native session on this same binding can request fresh continuation preparation. */
    private boolean originalContinuation(ExecutionWorkerAuthFilter.WorkerPrincipal worker,Long dispatch,Long turn) {
        if(dispatch!=null) {
            var row=one("SELECT executor_id,execution_epoch FROM dispatch WHERE tenant_id=? AND id=?",worker.tenantId(),dispatch);
            return number(row,"executor_id",0)==worker.executorId() && number(row,"execution_epoch",0)>0;
        }
        if(turn==null) return false;
        var row=one("SELECT t.owner_executor_id,t.execution_epoch,c.executor_id,c.session_ref,c.cli_session_ref FROM agent_conversation_turn t JOIN agent_conversation c ON c.tenant_id=t.tenant_id AND c.id=t.conversation_id WHERE t.tenant_id=? AND t.id=?",worker.tenantId(),turn);
        if(number(row,"executor_id",0)!=worker.executorId()) return false;
        if(number(row,"owner_executor_id",0)==worker.executorId() && number(row,"execution_epoch",0)>0) return true;
        if(row.get("session_ref")==null || row.get("cli_session_ref")==null) return false;
        var envelope=ManagedProtocol.decode(row.get("session_ref").toString());
        if(!(envelope.payload() instanceof SessionRef session) || !Objects.equals(session.sessionId(),row.get("cli_session_ref"))) return false;
        if(providerBindings==null) return false;
        var identity=one("SELECT provider_identity FROM executor WHERE tenant_id=? AND id=?",worker.tenantId(),worker.executorId());
        try {
            com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy.requireIdentity(session,json.readValue(identity.get("provider_identity").toString(),com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy.ProviderConfig.class));
            return true;
        } catch(java.io.IOException | NullPointerException invalid) { return false; }
    }
    private com.aliyun.autowonder.runtimeinstance.RuntimeInstanceDO requireManager(InstanceAuth manager, ControlFence fence) {
        if (manager == null || manager.scope() != Scope.MANAGER || instances == null) throw new SecurityException("Manager authorization required");
        ManagedProtocol.managed("controlFence/v1",fence);
        var row = instances.require(manager, true);
        if (fence == null || fence.managerEpoch().value() != row.getManagerEpoch()
                || fence.desiredRevision().value() != row.getDesiredRevision() || fence.commitRevision().value() != row.getCommitRevision()) throw new IllegalStateException("stale Manager control fence");
        return row;
    }
    private ExecutionWorkerAuthFilter.WorkerPrincipal workerForManager(InstanceAuth manager, ExecutionFence fence) {
        var row = one("SELECT * FROM executor WHERE tenant_id=? AND id=? FOR UPDATE", manager.tenantId(), fence.executorId().value());
        if (number(row,"runtime_instance_id",0) != manager.instanceId()) throw new SecurityException("cross-instance execution");
        return new ExecutionWorkerAuthFilter.WorkerPrincipal(manager.tenantId(), fence.executorId().value(), manager.instanceId(), fence.workerGeneration().value(), (String)row.get("token_ref"));
    }
    private Map<String,Object> lockBusiness(long tenant, Long dispatch, Long turn) {
        if ((dispatch == null) == (turn == null)) throw new IllegalArgumentException("one business target required");
        var row = one("SELECT * FROM " + (dispatch != null ? "dispatch" : "agent_conversation_turn") + " WHERE tenant_id=? AND id=? FOR UPDATE", tenant, dispatch != null ? dispatch : turn);
        if (dispatch != null && number(row,"is_deleted",1) != 0 || turn != null && !"IN".equals(row.get("direction"))) throw new SecurityException("business target unavailable");
        return row;
    }
    private Map<String,Object> one(String sql, Object... args) {
        var rows = jdbc.query(sql, (rs,n) -> {
            Map<String,Object> row = new HashMap<>();
            for (int i=1;i<=rs.getMetaData().getColumnCount();i++) { String name=rs.getMetaData().getColumnLabel(i); row.put(name, name.equals("lease_expires_at") ? rs.getTimestamp(i) : rs.getObject(i)); }
            return row;
        }, args);
        if (rows.size()!=1) throw new IllegalStateException("execution target missing"); return rows.get(0);
    }
    private Authority authority(Map<String,Object> row) {
        Object value=row.get("execution_authority"); if(value==null) return null;
        try { return json.readValue(value.toString(), Authority.class); } catch(java.io.IOException e) { throw new IllegalStateException("invalid persisted authority",e); }
    }
    private String encode(Authority value) {
        try { String data=json.writeValueAsString(value); if(data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384) throw new IllegalArgumentException("authority descriptor too large"); return data; }
        catch(java.io.IOException e) { throw new IllegalStateException(e); }
    }
    private void saveAuthority(long tenant, ExecutionFence fence, Authority value) {
        jdbc.update("UPDATE " + (fence.dispatchId()!=null ? "dispatch" : "agent_conversation_turn") + " SET execution_authority=? WHERE tenant_id=? AND id=?",encode(value),tenant,businessId(fence));
    }
    private static Preparation requirePreparation(Authority value,String requestId,ExecutionFence fence) {
        if(value==null || value.preparation()==null || !Objects.equals(value.preparation().requestId(),requestId) || !value.preparation().fence().equals(fence)) throw new IllegalStateException("unknown preparation"); return value.preparation();
    }
    private static ControlFence control(Map<String,Object> row) { return new ControlFence(Decimal.of(number(row,"manager_epoch",0)),Decimal.of(number(row,"desired_revision",0)),Decimal.of(number(row,"commit_revision",0))); }
    private static Long id(Decimal value) { return value==null?null:value.value(); }
    private static long businessId(ExecutionFence fence) { return fence.dispatchId()!=null?fence.dispatchId().value():fence.conversationTurnId().value(); }
    private static long number(Map<String,Object> row,String key,long fallback) { return row.get(key) instanceof Number value?value.longValue():fallback; }
    private static void requireAttempt(Map<String,Object> row,boolean dispatch,long expected) { if(number(row,dispatch?"attempt":"dispatch_attempt",-1)!=expected) throw new IllegalStateException("business attempt changed"); }
    private static void requireTransaction() { if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("admission transaction required"); }
    private static Instant parseObservedAt(String value) {
        try { return Instant.parse(value); } catch(RuntimeException invalid) { throw new IllegalArgumentException("invalid stop observation time"); }
    }
    private static void validateUnit(WorkerUnit unit) {
        if(unit==null || unit.childBirthIds().size()>50) throw new IllegalArgumentException("invalid Worker unit");
        for(String value:new String[]{unit.unitId(),unit.invocationId(),unit.bootId(),unit.processBirthId(),unit.cgroup()}) if(value==null || value.isBlank() || value.length()>512) throw new IllegalArgumentException("invalid Worker unit identity");
        for(String child:unit.childBirthIds()) if(child==null || child.isBlank() || child.length()>512) throw new IllegalArgumentException("invalid child identity");
    }

}
