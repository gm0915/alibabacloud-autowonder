package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionGrant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Commit-boundary guard, not an endpoint authorization cache. Caller must hold its existing
 * business prefix locks first (workitem execution-control -> agent -> SDLC, where applicable).
 * This guard then locks runtime_instance -> executor -> dispatch/turn and retains those locks
 * until the SAME business transaction commits. Never call after acquiring the owner row first.
 * Manager control state is deliberately not a continuing-execution revocation condition.
 */
@Component
public final class ExecutionFenceVerifier {
    private record Request(ExecutionWorkerAuthFilter.WorkerPrincipal worker, ExecutionGrant grant) {}
    private static final ThreadLocal<Request> REQUEST=new ThreadLocal<>();
    public void withContext(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ExecutionGrant grant,Runnable action) {
        var previous=REQUEST.get(); REQUEST.set(new Request(worker,grant));
        try { action.run(); } finally { if(previous==null) REQUEST.remove(); else REQUEST.set(previous); }
    }
    public void verifyContextForCommit(long tenant,long executor,long dispatchId) {
        var request=REQUEST.get();
        if(request==null || request.worker().tenantId()!=tenant || request.worker().executorId()!=executor
                || request.grant().fence().dispatchId()==null || request.grant().fence().dispatchId().value()!=dispatchId) throw new SecurityException("managed write context required");
        var subject=one("SELECT agent_id,sdlc_step_id FROM dispatch WHERE tenant_id=? AND id=?",tenant,dispatchId);
        lockAgentAndFlow(tenant,subject);
        verifyForTerminalCommit(request.worker(),request.grant());
        TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) { proofs.verify(request.grant()); }
        });
    }
    private org.springframework.transaction.support.TransactionTemplate transaction;
    @org.springframework.beans.factory.annotation.Autowired
    public void configureTransactions(org.springframework.transaction.PlatformTransactionManager manager) { transaction=new org.springframework.transaction.support.TransactionTemplate(manager); }
    private final JdbcTemplate jdbc;
    private final ManagedExecutionGrant proofs;
    private final ManagedCompatibilityGate gate;
    public ExecutionFenceVerifier(JdbcTemplate jdbc, ManagedExecutionGrant proofs, ManagedCompatibilityGate gate) {
        this.jdbc = jdbc; this.proofs = proofs; this.gate = gate;
    }
    public ManagedExecutionGrant.Verified verifyForCommit(ExecutionWorkerAuthFilter.WorkerPrincipal principal,
                                                         ExecutionGrant grant) {
        return verifyLocked(principal, grant, false, false);
    }
    public ManagedExecutionGrant.Verified verifyForRenewal(ExecutionWorkerAuthFilter.WorkerPrincipal principal, ExecutionGrant grant) {
        return verifyLocked(principal, grant, true, false);
    }
    /** Terminal business receipts do not grant permission to restart a stopped execution. */
    public ManagedExecutionGrant.Verified verifyForTerminalCommit(ExecutionWorkerAuthFilter.WorkerPrincipal principal,ExecutionGrant grant) {
        return verifyLocked(principal,grant,false,true);
    }
    private ManagedGenerationReceiptVerifier generationReceipts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setGenerationReceipts(ManagedGenerationReceiptVerifier value) {generationReceipts=value;}
    private volatile boolean authoritySchemaReady;
    public void requireManaged() {
        gate.requireMode("managed");
        if(!authoritySchemaReady) {
            Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name IN ('dispatch','agent_conversation_turn') AND column_name='execution_authority' AND data_type='json'",Integer.class);
            if(!Integer.valueOf(2).equals(count)) throw new ManagedCompatibilityGate.Unavailable("managed execution schema unavailable");
            authoritySchemaReady=true;
        }
    }
    private ManagedExecutionGrant.Verified verifyLocked(ExecutionWorkerAuthFilter.WorkerPrincipal principal, ExecutionGrant grant, boolean renewal,boolean terminalReceipt) {
        return verifyLocked(principal, grant, renewal, terminalReceipt, false).proof();
    }

    private record CheckedOwner(ManagedExecutionGrant.Verified proof, boolean terminalProgress) {}
    private CheckedOwner verifyLocked(ExecutionWorkerAuthFilter.WorkerPrincipal principal, ExecutionGrant grant,
            boolean renewal, boolean terminalReceipt, boolean progress) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("execution fence requires the business transaction");
        requireManaged();
        var proof = renewal ? proofs.verifyForRenewal(grant) : proofs.verify(grant); var instance = proof.instanceRef(); var fence = grant.fence();
        if (principal == null || instance.tenantId().value() != principal.tenantId()
                || instance.workspaceId().value() != principal.tenantId()
                || instance.runtimeInstanceId().value() != principal.instanceId()
                || fence.executorId().value() != principal.executorId()
                || fence.workerGeneration().value() != principal.generation()) throw denied();
        boolean terminalProgress = verifyOwner(principal, instance, fence, Instant.parse(grant.expiresAt()),
                terminalReceipt, false, false, progress ? proof.reservationId() : null);
        // Repeat expiry after potentially blocked locking reads; a long pause cannot commit an expired grant.
        return new CheckedOwner(renewal ? proofs.verifyForRenewal(grant) : proofs.verify(grant), terminalProgress);
    }
    /** Signed MCP identity is authenticated by the existing JWT service, never by request fields. */
    public void verifySignedForCommit(com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution identity) {
        verifySigned(identity, false);
    }
    private void verifySigned(com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution identity, boolean continuation) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("execution fence requires the business transaction");
        requireManaged();
        if (identity == null) throw denied();
        var instance = identity.instanceRef();
        var fence = identity.fence();
        if (instance.tenantId().value() != instance.workspaceId().value()) throw denied();
        var binding = one("SELECT token_ref FROM executor WHERE tenant_id=? AND id=?",
                instance.tenantId().value(), fence.executorId().value());
        var principal = new ExecutionWorkerAuthFilter.WorkerPrincipal(instance.tenantId().value(),
                fence.executorId().value(), instance.runtimeInstanceId().value(), fence.workerGeneration().value(),
                (String) binding.get("token_ref"));
        verifyOwner(principal, instance, fence, null, false, !continuation, continuation, null);
    }

    /** Existing lease-bound memory continuation; callers must additionally validate the frozen business claim. */
    public void verifySignedContinuationForCommit(com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution identity) {
        verifySigned(identity, true);
    }

    /** Binding-only result receipt boundary; deliberately grants no execution permission. */
    void verifyResultBinding(ExecutionWorkerAuthFilter.WorkerPrincipal principal,
            com.aliyun.autowonder.runtimeinstance.ManagedProtocol.InstanceRef original) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("result binding requires transaction");
        requireManaged();
        var runtime=one("SELECT installation_id FROM runtime_instance WHERE workspace_id=? AND id=? FOR SHARE",principal.tenantId(),principal.instanceId());
        if(original!=null && (original.tenantId().value()!=principal.tenantId() || original.workspaceId().value()!=principal.tenantId()
                || original.runtimeInstanceId().value()!=principal.instanceId() || !java.util.Objects.equals(original.installationId(),runtime.get("installation_id")))) throw denied();
        var binding=one("SELECT management_mode,runtime_instance_id,worker_generation,token_ref,is_deleted FROM executor WHERE tenant_id=? AND id=? FOR SHARE",principal.tenantId(),principal.executorId());
        if(!"managed".equals(binding.get("management_mode")) || number(binding,"is_deleted")!=0
                || number(binding,"runtime_instance_id")!=principal.instanceId() || number(binding,"worker_generation")!=principal.generation()
                || !java.util.Objects.equals(binding.get("token_ref"),principal.tokenRef())) throw denied();
    }

    private void requireUnexpired(Instant expires) {
        if (!expires.isAfter(proofs.now())) throw denied();
    }

    private boolean verifyOwner(ExecutionWorkerAuthFilter.WorkerPrincipal principal,
            com.aliyun.autowonder.runtimeinstance.ManagedProtocol.InstanceRef instance,
            com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence fence,
            Instant ceiling, boolean terminalReceipt, boolean requireLiveLease, boolean continuation, String progressReservation) {
        var runtime = one("SELECT installation_id FROM runtime_instance WHERE workspace_id=? AND id=? FOR SHARE",
                principal.tenantId(), principal.instanceId());
        if (!Objects.equals(runtime.get("installation_id"), instance.installationId())) throw denied();
        var binding = one("SELECT management_mode,runtime_instance_id,worker_generation,token_ref,is_deleted "
                        + "FROM executor WHERE tenant_id=? AND id=? FOR SHARE", principal.tenantId(), principal.executorId());
        if (!"managed".equals(binding.get("management_mode")) || number(binding,"is_deleted") != 0
                || number(binding,"runtime_instance_id") != principal.instanceId()
                || number(binding,"worker_generation") != principal.generation()
                || !Objects.equals(binding.get("token_ref"), principal.tokenRef())) throw denied();
        boolean dispatch = fence.dispatchId() != null;
        String sql = dispatch
                ? "SELECT executor_id AS owner_id,owner_worker_generation,execution_epoch,attempt AS business_attempt,lease_expires_at,status,is_deleted,execution_authority FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE"
                : "SELECT owner_executor_id AS owner_id,owner_worker_generation,execution_epoch,dispatch_attempt AS business_attempt,lease_expires_at,status,direction,execution_authority FROM agent_conversation_turn WHERE tenant_id=? AND id=? FOR UPDATE";
        var row = one(sql, principal.tenantId(), dispatch ? fence.dispatchId().value() : fence.conversationTurnId().value());
        if (number(row,"owner_id") != principal.executorId() || number(row,"owner_worker_generation") != principal.generation()
                || number(row,"execution_epoch") != fence.executionEpoch().value()
                || number(row,"business_attempt") != fence.attempt().value()) throw denied();
        boolean terminalProgress = dispatch && progressReservation != null
                && DispatchStatus.isNonCancelledTerminal((String)row.get("status"));
        if (dispatch && (number(row,"is_deleted") != 0 || (!Set.of("DISPATCHED","ACKED","RUNNING","PAUSING","PAUSE_FAILED").contains(row.get("status"))
                    && !terminalProgress && !(continuation && "SUCCEEDED".equals(row.get("status")))))) throw denied();
        if (!dispatch && (!"IN".equals(row.get("direction")) || !"PROCESSING".equals(row.get("status")))) throw denied();
        Timestamp lease = row.get("lease_expires_at") instanceof Timestamp value ? value : null;
        if (!continuation && (lease == null || (ceiling != null && ceiling.isAfter(lease.toInstant())))) throw denied();
        if (terminalProgress && row.get("execution_authority") == null) throw denied();
        if(row.get("execution_authority")!=null) {
            try {
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                var authority = mapper.readTree(row.get("execution_authority").toString());
                if (terminalProgress) {
                    var preparation = authority.path("preparation");
                    if (!"CONSUMED".equals(preparation.path("state").textValue())
                            || !progressReservation.equals(authority.path("reservationId").textValue())
                            || !instance.equals(mapper.treeToValue(preparation.path("instanceRef"), instance.getClass()))
                            || !fence.equals(mapper.treeToValue(preparation.path("fence"), fence.getClass()))) throw denied();
                }
                if(!terminalReceipt && authority.hasNonNull("stopReceipt")) throw denied();
            } catch(java.io.IOException malformed) { throw denied(); }
        }
        if (requireLiveLease) {
            Instant expires = lease.toInstant();
            requireUnexpired(expires);
            TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) { requireUnexpired(expires); }
            });
        }
        return terminalProgress;
    }

    /** Managed-only canonical owner read; callers already hold the result prefix/subject transaction locks. */
    public boolean ownsOriginalResult(ManagedResultOrigin origin,long tenant,long dispatch) {
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("result owner requires its decision transaction");
        requireManaged();var fence=origin.fence();
        if(origin.instanceRef().tenantId().value()!=tenant || fence.dispatchId()==null || fence.dispatchId().value()!=dispatch)return false;
        var row=one("SELECT executor_id,owner_worker_generation,execution_epoch,attempt FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",tenant,dispatch);
        return number(row,"executor_id")==fence.executorId().value() && number(row,"owner_worker_generation")==fence.workerGeneration().value()
                && number(row,"execution_epoch")==fence.executionEpoch().value() && number(row,"attempt")==fence.attempt().value();
    }

    /** Trusted server reconciliation of a capsule already frozen on its existing domain row. */
    public void executeStoredLifecycleReceipt(String capsule,long dispatchId,Runnable receipt) {
        var origin=proofs.verifyResultOrigin(capsule);var fence=origin.fence();
        var binding=one("SELECT token_ref FROM executor WHERE tenant_id=? AND id=?",origin.instanceRef().tenantId().value(),fence.executorId().value());
        executeLifecycleReceipt(new ExecutionWorkerAuthFilter.WorkerPrincipal(origin.instanceRef().tenantId().value(),fence.executorId().value(),origin.instanceRef().runtimeInstanceId().value(),fence.workerGeneration().value(),(String)binding.get("token_ref")),capsule,dispatchId,receipt);
    }

    /** Durable pause receipts carry a non-action origin, never a replayable action credential. */
    public void executeLifecycleReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatchId,Runnable receipt) {
        executeLifecycleReceipt(worker,capsule,dispatchId,ManagedGenerationReceiptVerifier.requestReference(),receipt);
    }
    public void executeLifecycleReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatchId,String transitionReference,Runnable receipt) {
        executeReceipt(worker,capsule,dispatchId,transitionReference,false,receipt);
    }
    /** Same-generation, stopped original owner rebuilding a checkpoint for a previously paused execution. */
    void executePausedCheckpointReplay(ExecutionWorkerAuthFilter.WorkerPrincipal worker, String capsule,
                                      long dispatch, java.util.function.Consumer<Boolean> publish) {
        var origin = proofs.verifyResultOrigin(capsule);
        executeLifecycleReceipt(worker, capsule, dispatch, () -> {
            var row = one("SELECT status,execution_authority FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",
                    worker.tenantId(), dispatch);
            if (!Set.of("PAUSE_FAILED", "PAUSING", "PAUSED").contains(row.get("status"))
                    || row.get("execution_authority") == null) throw denied();
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            try {
                var authority = mapper.readTree(row.get("execution_authority").toString());
                var stop = authority.path("stopReceipt");
                if (!capsule.equals(authority.path("resultOriginCapsule").textValue())
                        || !"CONFIRMED_STOPPED".equals(stop.path("state").textValue())
                        || !origin.fence().equals(mapper.treeToValue(stop.path("fence"),
                                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence.class))) throw denied();
            } catch (java.io.IOException invalid) { throw denied(); }
            verifyBusinessForCommit(worker.tenantId(), origin.fence());
            // The pause receipt belongs to the original dispatch even when no rework is queued.
            // Waiter lookup and activation remain with the existing workitem-scoped pause workflow.
            publish.accept("PAUSED".equals(row.get("status")));
        });
    }

    /** Explicit bounded receipt readback only; this does not authorize a mutation payload. */
    public void executeOriginReadback(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatchId,Runnable readback) {
        executeReceipt(worker,capsule,dispatchId,ManagedGenerationReceiptVerifier.requestReference(),true,readback);
    }
    /** Validate a crossgeneration archive before any object/sidecar preparation effects. */
    public void preflightCompletionReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatchId,
            com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionCheckpoint body) {
        if(proofs.verifyResultOrigin(capsule).fence().workerGeneration().value()!=worker.generation())
            executeCompletionReceipt(worker,capsule,dispatchId,body,()->{});
    }
    public void executeCompletionReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatchId,
            com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionCheckpoint body,Runnable receipt) {
        String reference=ManagedGenerationReceiptVerifier.requestReference();var origin=proofs.verifyResultOrigin(capsule);
        executeReceipt(worker,capsule,dispatchId,reference,true,()->{
            if(origin.fence().workerGeneration().value()!=worker.generation() && (generationReceipts==null
                    || !generationReceipts.verifyCheckpoint(worker,origin,reference,capsule,body)))throw denied();
            receipt.run();
        });
    }
    public void executeTaskReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatchId,String reference,
            com.aliyun.autowonder.json.JSONObject frame,Runnable receipt) {
        var origin=proofs.verifyResultOrigin(capsule);
        executeReceipt(worker,capsule,dispatchId,reference,true,()->{
            if(origin.fence().workerGeneration().value()!=worker.generation() && (generationReceipts==null
                    || !generationReceipts.verifyTaskReceipt(worker,origin,reference,capsule,frame)))throw denied();
            receipt.run();
        });
    }
    public enum PublicationEffect { ARTIFACT, USAGE, MEMORY_DELTA, EVOLUTION_DELTA }
    /** Opaque, callback-lifetime permit for one already verified immutable publication; never an action grant. */
    public static final class PublicationPermit {
        private final long tenant,dispatch,agent,owner;private final String sourceType,objectRef,artifactType;
        private final com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication file;
        private final PublicationPermit parent;
        private final ExecutionWorkerAuthFilter.WorkerPrincipal worker;
        private final String contentSha256;
        private final long contentSize;
        private final org.springframework.transaction.support.TransactionSynchronization transactionScope;
        private final Thread thread=Thread.currentThread();private boolean open=true;
        private PublicationPermit(long tenant,long dispatch,long agent,long owner,String sourceType,String objectRef,String artifactType,
                com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication file,
                ExecutionWorkerAuthFilter.WorkerPrincipal worker) {
            this.tenant=tenant;this.dispatch=dispatch;this.agent=agent;this.owner=owner;this.sourceType=sourceType;this.objectRef=objectRef;this.artifactType=artifactType;this.file=file;
            this.worker=worker;this.parent=null;this.contentSha256=file.sha256();this.contentSize=file.sizeBytes().value();
            this.transactionScope=new org.springframework.transaction.support.TransactionSynchronization() {};
            TransactionSynchronizationManager.registerSynchronization(transactionScope);
        }
        private PublicationPermit(PublicationPermit parent, com.aliyun.autowonder.artifact.LogArchiveUpload.VerifiedArchive archive) {
            this.tenant=parent.tenant;this.dispatch=parent.dispatch;this.agent=parent.agent;this.owner=parent.owner;
            this.sourceType=parent.sourceType;this.objectRef=parent.objectRef;this.artifactType=parent.artifactType;
            this.file=parent.file;this.worker=parent.worker;this.parent=parent;
            this.contentSha256=archive.decodedSha256();this.contentSize=archive.object().getSize();
            this.transactionScope=parent.transactionScope;
        }
        private void active(long tenant,long dispatch) {
            if(parent!=null)parent.active(tenant,dispatch);
            if(!open || thread!=Thread.currentThread() || !TransactionSynchronizationManager.isActualTransactionActive() || objectRef==null
                    || !TransactionSynchronizationManager.isSynchronizationActive()
                    || !TransactionSynchronizationManager.getSynchronizations().contains(transactionScope)
                    || this.tenant!=tenant || this.dispatch!=dispatch)throw denied();
        }
        public void requireEffect(PublicationEffect effect,long tenant,long dispatch) {
            active(tenant,dispatch);String path=file.path().startsWith("artifacts/output/")?file.path().substring("artifacts/output/".length()):file.path();
            if(effect==PublicationEffect.USAGE && !(path.equals("observability/usage.json") || path.endsWith("/observability/usage.json"))
                    || effect==PublicationEffect.MEMORY_DELTA && !path.equals("learning_delta/memory_delta.json")
                    || effect==PublicationEffect.EVOLUTION_DELTA && !path.equals("learning_delta/evolution_delta.json"))throw denied();
        }
        public void requireFile(PublicationEffect effect,long tenant,long dispatch,long agent,String name,byte[] bytes) {
            requireEffect(effect,tenant,dispatch);
            if(this.agent!=agent || !file.path().equals(name) || bytes==null || bytes.length!=contentSize
                    || !contentSha256.equals(sha(bytes)))throw denied();
        }
        public void requireAgent(PublicationEffect effect,long tenant,long agent) {requireEffect(effect,tenant,dispatch);if(this.agent!=agent)throw denied();}
        public void requireRecord(long tenant,long dispatch,String type,long owner,String path,String artifactType,String ref,long bytes) {
            requireEffect(PublicationEffect.ARTIFACT,tenant,dispatch);
            if(!sourceType.equals(type) || this.owner!=owner || !file.path().equals(path) || !Objects.equals(this.artifactType,artifactType)
                    || !objectRef.equals(ref) || contentSize!=bytes)throw denied();
        }
        /** Exact wire authorization stays intact; only decoder-minted evidence changes the business byte identity. */
        public PublicationPermit decodedArchive(com.aliyun.autowonder.artifact.LogArchiveUpload.VerifiedArchive archive) {
            active(tenant,dispatch);
            if(parent!=null || archive==null || archive.tenant()!=tenant || archive.dispatch()!=dispatch
                    || archive.owner()!=owner || !Objects.equals(archive.sourceType(),sourceType)
                    || !file.path().equals(archive.path()) || !file.sha256().equals(archive.manifestSha256())
                    || file.sizeBytes().value()!=archive.manifestSize() || !objectRef.equals(archive.object().getOssRef()))throw denied();
            return new PublicationPermit(this,archive);
        }
        /** Called only after the controller reauthenticates under this receipt's dispatch lock. */
        public String authenticatedTraceMetadata(com.aliyun.autowonder.artifact.DaemonUploadAuthenticator.AuthResult auth) {
            active(tenant,dispatch);
            String path=file.path().startsWith("artifacts/output/")?file.path().substring("artifacts/output/".length()):file.path();
            if(!(path.equals("observability/trace.json") || path.endsWith("/observability/trace.json"))
                    || auth==null || !auth.isSuccess() || !worker.equals(auth.getManagedPrincipal())
                    || auth.getTenantId()!=tenant || auth.getWorkitemId()!=owner || auth.getAgentId()!=agent
                    || !sourceType.equals(auth.getSourceType().name()) || auth.getRuntimeArchiveIdentity()==null)throw denied();
            return new com.aliyun.autowonder.json.JSONObject().fluentPut("runtimeArchiveIdentity",auth.getRuntimeArchiveIdentity()).toJSONString();
        }
        public long dispatchId(){return dispatch;}
        private static String sha(byte[] bytes) {try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    }
    /** Immutable source context only. Each original evolution mutation reacquires its own verified transaction. */
    public final class EvolutionReceipt implements AutoCloseable {
        private final ExecutionWorkerAuthFilter.WorkerPrincipal worker;private final String capsule,reference,objectRef,artifactType;
        private final com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication file;
        private final Thread thread=Thread.currentThread();private final long agent;private boolean open=true;
        private EvolutionReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,String reference,
                com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication file,String objectRef,String artifactType,long agent) {
            this.worker=worker;this.capsule=capsule;this.reference=reference;this.file=file;this.objectRef=objectRef;this.artifactType=artifactType;this.agent=agent;
        }
        public void requireAgent(PublicationEffect effect,long tenant,long agent) {
            if(!open || thread!=Thread.currentThread() || effect!=PublicationEffect.EVOLUTION_DELTA || worker.tenantId()!=tenant || this.agent!=agent)throw denied();
        }
        public void requireFile(PublicationEffect effect,long tenant,long dispatch,long agent,String path,byte[] bytes) {
            requireAgent(effect,tenant,agent);
            executePublicationReceipt(worker,capsule,dispatch,reference,file,objectRef,artifactType,permit->permit.requireFile(effect,tenant,dispatch,agent,path,bytes));
        }
        public <T> T commitEvolution(long tenant,long agent,java.util.function.Supplier<T> mutation) {
            requireAgent(PublicationEffect.EVOLUTION_DELTA,tenant,agent);
            var result=new java.util.concurrent.atomic.AtomicReference<T>();
            executePublicationReceipt(worker,capsule,fileDispatch(),reference,file,objectRef,artifactType,permit->{permit.requireAgent(PublicationEffect.EVOLUTION_DELTA,tenant,agent);result.set(mutation.get());});
            return result.get();
        }
        private long fileDispatch(){return proofs.verifyResultOrigin(capsule).fence().dispatchId().value();}
        @Override public void close(){open=false;}
    }
    public EvolutionReceipt evolutionReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatch,String reference,
            com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication file,String objectRef,String artifactType) {
        var result=new java.util.concurrent.atomic.AtomicReference<EvolutionReceipt>();
        executePublicationReceipt(worker,capsule,dispatch,reference,file,objectRef,artifactType,permit->{
            permit.requireEffect(PublicationEffect.EVOLUTION_DELTA,worker.tenantId(),dispatch);
            result.set(new EvolutionReceipt(worker,capsule,reference,file,objectRef,artifactType,permit.agent));
        });
        return result.get();
    }
    public void preflightPublicationReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatch,String reference,
            com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication file) {
        executePublicationReceipt(worker,capsule,dispatch,reference,file,null,null,permit->{});
    }
    public void executePublicationReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatch,String reference,
            com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication file,String objectRef,String artifactType,
            java.util.function.Consumer<PublicationPermit> publication) {
        var origin=proofs.verifyResultOrigin(capsule);
        executeReceipt(worker,capsule,dispatch,reference,true,()->{
            if(generationReceipts==null || !generationReceipts.verifyPublication(worker,origin,reference,capsule,file))throw denied();
            verifyBusinessForCommit(worker.tenantId(),origin.fence());
            var owner=one("SELECT source_type,workitem_id,agent_id,status FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",worker.tenantId(),dispatch);
            if(!Set.of("DISPATCHED","ACKED","RUNNING","PAUSING","PAUSE_FAILED").contains(owner.get("status")))throw denied();
            var permit=new PublicationPermit(worker.tenantId(),dispatch,number(owner,"agent_id"),number(owner,"workitem_id"),Objects.toString(owner.get("source_type")),objectRef,artifactType,file,worker);
            try {publication.accept(permit);}finally{permit.open=false;}
        });
    }
    private void executeReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,long dispatchId,String transitionReference,boolean inheritedReceipt,Runnable receipt) {
        var origin=proofs.verifyResultOrigin(capsule);
        var fence=origin.fence();
        if(fence.dispatchId()==null || fence.dispatchId().value()!=dispatchId
                || origin.instanceRef().tenantId().value()!=worker.tenantId()
                || fence.executorId().value()!=worker.executorId()
                || fence.workerGeneration().value()!=worker.generation() && (!inheritedReceipt || generationReceipts==null
                    || !generationReceipts.verify(worker,origin,transitionReference,capsule))) throw denied();
        if(transaction==null) throw new IllegalStateException("receipt transaction unavailable");
        transaction.executeWithoutResult(status->{
            lockSubjectPrefix(worker.tenantId(),fence);
            verifyResultBinding(worker,origin.instanceRef());
            var row=one("SELECT executor_id,owner_worker_generation,execution_epoch,attempt,is_deleted FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",worker.tenantId(),dispatchId);
            if(number(row,"is_deleted")!=0 || number(row,"executor_id")!=worker.executorId()
                    || number(row,"owner_worker_generation")!=fence.workerGeneration().value()
                    || number(row,"execution_epoch")!=fence.executionEpoch().value()
                    || number(row,"attempt")!=fence.attempt().value()) throw denied();
            receipt.run();
        });
    }

    /** Native fees can be reconciled after an accepted stop; this grants no business-write authority. */
    public void executeNativeUsageReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker, String capsule, long dispatchId,
            java.util.List<com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingNativeUsage> scopes,
            Runnable receipt) {
        var origin = proofs.verifyResultOrigin(capsule);
        var fence = origin.fence();
        ManagedGenerationReceiptVerifier.nativeUsageScopes(capsule, scopes);
        boolean inherited = fence.workerGeneration().value() != worker.generation();
        if (fence.dispatchId() == null || fence.dispatchId().value() != dispatchId
                || origin.instanceRef().tenantId().value() != worker.tenantId()
                || fence.executorId().value() != worker.executorId()
                || inherited && (generationReceipts == null || !generationReceipts.verifyNativeUsage(worker, origin,
                    ManagedGenerationReceiptVerifier.requestReference(), capsule, scopes))) throw denied();
        if (transaction == null) throw new IllegalStateException("receipt transaction unavailable");
        transaction.executeWithoutResult(status -> {
            lockSubjectPrefix(worker.tenantId(), fence);
            verifyResultBinding(worker, origin.instanceRef());
            var row = one("SELECT executor_id,owner_worker_generation,execution_epoch,attempt,is_deleted FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",
                    worker.tenantId(), dispatchId);
            if (number(row, "is_deleted") != 0 || number(row, "executor_id") != worker.executorId()
                    || (inherited ? number(row, "attempt") < fence.attempt().value()
                        : number(row, "attempt") != fence.attempt().value()
                            || number(row, "owner_worker_generation") != fence.workerGeneration().value()
                            || number(row, "execution_epoch") != fence.executionEpoch().value())) throw denied();
            receipt.run();
        });
    }

    public void executeSigned(com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution identity, Runnable action) {
        if (transaction == null) throw new IllegalStateException("execution transaction unavailable");
        transaction.executeWithoutResult(status -> {
            lockSubjectPrefix(identity.instanceRef().tenantId().value(), identity.fence());
            verifySignedForCommit(identity);
            verifyBusinessForCommit(identity.instanceRef().tenantId().value(),identity.fence());
            action.run();
        });
    }

    /** A current grant may still report diagnostics for its own finished dispatch. */
    public void executeDispatchProgress(ExecutionWorkerAuthFilter.WorkerPrincipal worker, ExecutionGrant grant,
            Runnable activeProgress, Runnable terminalDiagnostics) {
        if (transaction == null) throw new IllegalStateException("execution transaction unavailable");
        var fence = proofs.verify(grant).grant().fence();
        if (fence.dispatchId() == null) throw denied();
        transaction.executeWithoutResult(status -> {
            lockSubjectPrefix(worker.tenantId(), fence);
            var owner = verifyLocked(worker, grant, false, false, true);
            verifyBusinessForCommit(worker.tenantId(), fence);
            checkBeforeCommit(grant);
            if (owner.terminalProgress()) terminalDiagnostics.run();
            else activeProgress.run();
        });
    }

    /** Actual async Worker write: locks are held through nested REQUIRED domain transactions. */
    public void execute(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ExecutionGrant grant,Runnable action) { execute(worker,grant,action,false); }
    public void executeTerminalReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ExecutionGrant grant,Runnable action) { execute(worker,grant,action,true); }
    private void execute(ExecutionWorkerAuthFilter.WorkerPrincipal worker, ExecutionGrant grant, Runnable action,boolean terminalReceipt) {
        if(transaction==null) throw new IllegalStateException("execution transaction unavailable");
        var fence=proofs.verify(grant).grant().fence();
        transaction.executeWithoutResult(status -> {
            lockSubjectPrefix(worker.tenantId(), fence);
            if(terminalReceipt) verifyForTerminalCommit(worker,grant); else { verifyForCommit(worker,grant);verifyBusinessForCommit(worker.tenantId(),fence); }
            TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) { proofs.verify(grant); }
            });
            action.run();
        });
    }
    void checkBeforeCommit(ExecutionGrant grant) {
        TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) { proofs.verify(grant); }
        });
    }

    public enum TargetKind { WORKITEM, SCHEDULED_TASK, AGENT, SDLC }
    public record Target(TargetKind kind,long id) {
        public static Target workitem(long id) { return new Target(TargetKind.WORKITEM,id); }
        public static Target scheduledTask(long id) { return new Target(TargetKind.SCHEDULED_TASK,id); }
        public static Target agent(long id) { return new Target(TargetKind.AGENT,id); }
        public static Target sdlc(long id) { return new Target(TargetKind.SDLC,id); }
    }
    void lockSubjectPrefix(long tenant,com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence fence,Target... targets) {
        lockSubjectPrefix(tenant, fence.dispatchId() == null ? null : fence.dispatchId().value(),
                fence.conversationTurnId() == null ? null : fence.conversationTurnId().value(), targets);
    }

    private void lockSubjectPrefix(long tenant, Long dispatchId, Long conversationTurnId, Target... targets) {
        var rows=new java.util.EnumMap<TargetKind,java.util.TreeMap<Long,Boolean>>(TargetKind.class);
        for(var kind:TargetKind.values()) rows.put(kind,new java.util.TreeMap<>());
        for(var target:targets) if(target!=null && target.id()>0) rows.get(target.kind()).put(target.id(),true);
        if(dispatchId!=null) {
            var subject=one("SELECT source_type,workitem_id,agent_id,sdlc_step_id FROM dispatch WHERE tenant_id=? AND id=?",tenant,dispatchId);
            if("WORKITEM".equals(subject.get("source_type"))) rows.get(TargetKind.WORKITEM).put(number(subject,"workitem_id"),true);
            if(subject.get("agent_id")!=null) rows.get(TargetKind.AGENT).putIfAbsent(number(subject,"agent_id"),false);
            if(subject.get("sdlc_step_id")!=null) {
                var flows=jdbc.queryForList("SELECT sdlc_id FROM sdlc_step WHERE tenant_id=? AND id=?",Long.class,tenant,subject.get("sdlc_step_id"));
                if(!flows.isEmpty()) rows.get(TargetKind.SDLC).putIfAbsent(flows.get(0),false);
            }
        } else {
            var turn=one("SELECT conversation_id FROM agent_conversation_turn WHERE tenant_id=? AND id=?",tenant,conversationTurnId);
            String name="agent-conversation:"+tenant+":"+turn.get("conversation_id");
            if(!Integer.valueOf(1).equals(jdbc.queryForObject("SELECT GET_LOCK(?,5)",Integer.class,name))) throw new IllegalStateException("conversation lock busy");
            TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void afterCompletion(int completion) { jdbc.queryForObject("SELECT RELEASE_LOCK(?)",Integer.class,name); }
            });
        }
        for(var kind:TargetKind.values()) for(var row:rows.get(kind).entrySet()) {
            String table=switch(kind) { case WORKITEM->"workitem";case SCHEDULED_TASK->"scheduled_task";case AGENT->"agent";case SDLC->"sdlc"; };
            jdbc.queryForList("SELECT id FROM "+table+" WHERE "+(kind==TargetKind.SCHEDULED_TASK?"workspace_id":"tenant_id")+"=? AND id=? FOR "+(row.getValue()?"UPDATE":"SHARE"),tenant,row.getKey());
            if(kind==TargetKind.WORKITEM) {
                jdbc.update("INSERT INTO workitem_execution_control(tenant_id,workitem_id) VALUES(?,?) ON DUPLICATE KEY UPDATE workitem_id=workitem_id",tenant,row.getKey());
                jdbc.queryForList("SELECT closed FROM workitem_execution_control WHERE tenant_id=? AND workitem_id=? FOR UPDATE",tenant,row.getKey());
            }
        }
    }
    void verifyBusinessForCommit(long tenant,com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence fence) {
        if(businessFencedForCommit(tenant,fence))throw denied();
    }
    boolean businessFencedForCommit(long tenant,com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence fence) {
        return fence.dispatchId()!=null && dispatchBusinessFencedForCommit(tenant, fence.dispatchId().value());
    }

    private boolean dispatchBusinessFencedForCommit(long tenant, long dispatchId) {
        var subject=one("SELECT source_type,workitem_id FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",tenant,dispatchId);
        if("WORKITEM".equals(subject.get("source_type"))) {
            var closed=jdbc.queryForList("SELECT closed FROM workitem_execution_control WHERE tenant_id=? AND workitem_id=? FOR UPDATE",Integer.class,tenant,subject.get("workitem_id"));
            if(!closed.isEmpty() && closed.get(0)!=0) return true;
        }
        if(!jdbc.queryForList("SELECT dispatch_id FROM dispatch_recovery WHERE tenant_id=? AND dispatch_id=? AND cancel_requested=1 FOR UPDATE",tenant,dispatchId).isEmpty()) return true;
        if(!jdbc.queryForList("SELECT dispatch_id FROM dispatch_workflow_snapshot WHERE tenant_id=? AND dispatch_id=? AND fenced_by_restart_key IS NOT NULL FOR UPDATE",tenant,dispatchId).isEmpty()) return true;
        return false;
    }

    /** Ordinary private outputs belong to the logical executor even after it restarts. */
    void verifyCompletedArtifactOwner(ExecutionWorkerAuthFilter.WorkerPrincipal worker, long dispatchId,
            ExecutionSourceType sourceType, long sourceId, Target... targets) {
        long tenant = worker.tenantId();
        lockSubjectPrefix(tenant, dispatchId, null, targets);
        verifyResultBinding(worker, null);
        var dispatch = one("SELECT executor_id,source_type,workitem_id,status,is_deleted "
                + "FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE", tenant, dispatchId);
        if (number(dispatch,"is_deleted") != 0 || number(dispatch,"executor_id") != worker.executorId()
                || number(dispatch,"workitem_id") != sourceId || !sourceType.name().equals(dispatch.get("source_type"))
                || !DispatchStatus.isNonCancelledTerminal((String)dispatch.get("status")) || dispatchBusinessFencedForCommit(tenant, dispatchId))
            throw denied();
    }

    private void lockAgentAndFlow(long tenant,Map<String,Object> subject) {
        jdbc.queryForList("SELECT id FROM agent WHERE tenant_id=? AND id=? FOR SHARE",tenant,subject.get("agent_id"));
        if(subject.get("sdlc_step_id")!=null) {
            var flows=jdbc.queryForList("SELECT sdlc_id FROM sdlc_step WHERE tenant_id=? AND id=?",Long.class,tenant,subject.get("sdlc_step_id"));
            if(!flows.isEmpty()) jdbc.queryForList("SELECT id FROM sdlc WHERE tenant_id=? AND id=? FOR SHARE",tenant,flows.get(0));
        }
    }
    private Map<String,Object> one(String sql, Object... args) {
        var rows = jdbc.query(sql, (rs, index) -> {
            Map<String,Object> row = new java.util.HashMap<>();
            for (int column = 1; column <= rs.getMetaData().getColumnCount(); column++) {
                String name = rs.getMetaData().getColumnLabel(column);
                row.put(name, name.equals("lease_expires_at") ? rs.getTimestamp(column) : rs.getObject(column));
            }
            return row;
        }, args);
        if (rows.size() != 1) throw denied();
        return rows.get(0);
    }
    private static long number(Map<String,Object> row, String key) {
        Object value = row.get(key); return value instanceof Number n ? n.longValue() : Long.MIN_VALUE;
    }
    private static SecurityException denied() { return new SecurityException("stale execution owner"); }
}
