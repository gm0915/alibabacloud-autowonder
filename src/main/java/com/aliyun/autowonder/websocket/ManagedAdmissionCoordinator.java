package com.aliyun.autowonder.websocket;

import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.redis.RedisManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Bounded prepare outside database transactions. WS readiness is only a reference signal. */
@Component
public class ManagedAdmissionCoordinator {
    public record Prepared(ExecutionWorkerAuthFilter.WorkerPrincipal worker,
                           ExecutionOwnershipService.Preparation preparation, String sessionId) {}
    public static class Deferred extends IllegalStateException { public Deferred() { super("managed admission not prepared"); } }
    private final ExecutorDao executors;
    private final ExecutionOwnershipService ownership;
    private final SessionRegistry sessions;
    private final PresenceManager presence;
    private final RedisManager redis;
    private final Semaphore pending=new Semaphore(256);
    private final ObjectMapper json=new ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    public ManagedAdmissionCoordinator(ExecutorDao executors,ExecutionOwnershipService ownership,SessionRegistry sessions,
                                       PresenceManager presence,RedisManager redis) {
        this.executors=executors; this.ownership=ownership; this.sessions=sessions; this.presence=presence; this.redis=redis;
    }
    public Prepared prepare(DispatchDO dispatch) { return prepare(dispatch.getTenantId(),dispatch.getExecutorId(),dispatch.getId(),null,dispatch.getAttempt()); }
    public Prepared prepare(long tenant,long executor,Long dispatchId,Long turnId,int attempt) {
        var binding=executors.findById(executor);
        if(binding==null || !java.util.Objects.equals(binding.getTenantId(),tenant)) throw new Deferred();
        if(binding.getManagementMode()==null || "legacy".equals(binding.getManagementMode())) return null;
        if(!"managed".equals(binding.getManagementMode())) throw new Deferred();
        String sessionId=presence.currentSessionId(executor);
        if(sessionId==null || !pending.tryAcquire()) throw new Deferred();
        try {
            if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("prepare network wait must be outside transaction");
            var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(tenant,executor,binding.getRuntimeInstanceId(),binding.getWorkerGeneration(),binding.getTokenRef());
            ExecutionOwnershipService.Preparation prep;
            try { prep=ownership.prepare(worker,dispatchId,turnId,attempt); }
            catch(IllegalStateException | SecurityException unavailable) { throw new Deferred(); }
            if (!"REQUESTED".equals(prep.state()) && !"PREPARED".equals(prep.state())) throw new Deferred();
            // Reconfirm readiness on the current session without resetting the persisted Manager attestation.
            var request = new ExecutionOwnershipService.Preparation(prep.requestId(), prep.instanceRef(),
                    prep.controlFence(), prep.fence(), prep.expiresAt(), "REQUESTED", null, null, null);
            String payload=json.writeValueAsString(Map.of("type","TASK_ADMISSION_PREPARE","protocolVersion",1,
                    "executorId",Long.toString(executor),"sessionId",sessionId,"preparation",request));
            var local=sessions.findByExecutorId(executor);
            if(local!=null && local.getSession().isOpen() && local.getSessionId().equals(sessionId)) local.sendText(payload);
            else redis.publish(WsDispatchTransport.BROADCAST_CHANNEL,payload);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(System.nanoTime()<deadline && presence.isCurrentSession(executor,sessionId)) {
                if(sessionId.equals(redis.getString(readyKey(tenant,prep.requestId())))) {
                    if(!presence.isCurrentSession(executor,sessionId)) throw new Deferred();
                    return new Prepared(worker,prep,sessionId);
                }
                Thread.sleep(50);
            }
            throw new Deferred();
        } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new Deferred();
        } catch(java.io.IOException transport) { throw new Deferred(); }
        finally { pending.release(); }
    }
    public void ready(ExecutorSession session,long dispatchId,Long turnId,String requestId) {
        if(!sessions.isCurrent(session) || !presence.isCurrentSession(session.getExecutorId(),session.getSessionId())) return;
        if(ownership.preparedReferenceMatches(session.getTenantId(),session.getExecutorId(),dispatchId>0?dispatchId:null,turnId,requestId))
            redis.setWithExpire(readyKey(session.getTenantId(),requestId),session.getSessionId(),30);
    }
    public boolean current(Prepared prepared) { return prepared!=null && presence.isCurrentSession(prepared.worker().executorId(),prepared.sessionId()); }
    private static String readyKey(long tenant,String requestId) { return "managed:admission:"+tenant+":"+requestId; }
}
