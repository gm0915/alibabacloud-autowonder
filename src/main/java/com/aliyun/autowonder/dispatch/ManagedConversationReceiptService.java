package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.*;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

/** Only existing conversation receipt identities; never a source of execution/tool authority. */
@Service
public final class ManagedConversationReceiptService {
    private ManagedGenerationReceiptVerifier generations;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setGenerationReceipts(ManagedGenerationReceiptVerifier value) {generations=value;}
    private static final ThreadLocal<String> ORIGIN=new ThreadLocal<>();
    private final JdbcTemplate jdbc;private final ManagedExecutionGrant proofs;private final ExecutionFenceVerifier fences;private final TransactionTemplate tx;
    public ManagedConversationReceiptService(JdbcTemplate jdbc,ManagedExecutionGrant proofs,ExecutionFenceVerifier fences,PlatformTransactionManager manager) {this.jdbc=jdbc;this.proofs=proofs;this.fences=fences;tx=new TransactionTemplate(manager);}
    public boolean receive(ExecutionWorkerAuthFilter.WorkerPrincipal worker,JSONObject frame,Runnable apply,Runnable replay,Runnable resolved) {
        String type=frame.getString("type");
        if(!Set.of("CONVERSATION_TURN_ACK","CONVERSATION_TURN_EVENT","CONVERSATION_ELICITATION_REPLY_ACK","CONVERSATION_TURN_USAGE").contains(type)) return false;
        boolean usageOnly = "CONVERSATION_TURN_USAGE".equals(type);
        var origin=proofs.verifyResultOrigin(frame.getString("resultOriginCapsule"));var fence=origin.fence();
        if (usageOnly) validateNativeUsage(frame);
        boolean inherited = fence.workerGeneration().value() != worker.generation();
        if(fence.conversationTurnId()==null || fence.conversationTurnId().value()!=frame.getLongValue("turnId")
                || fence.attempt().value()!=frame.getIntValue("dispatchAttempt") || fence.executorId().value()!=worker.executorId()
                || origin.instanceRef().tenantId().value()!=worker.tenantId()
                || inherited && (generations==null || !(usageOnly
                    ? generations.verifyNativeUsage(worker,origin,frame.getString("storageHandoffReceipt"),frame.getString("resultOriginCapsule"),frame.get("nativeUsageScopes"))
                    : generations.verifyConversation(worker,origin,frame.getString("storageHandoffReceipt"),frame.getString("resultOriginCapsule"),frame)))) throw new SecurityException("conversation receipt identity mismatch");
        return Boolean.TRUE.equals(tx.execute(status->{
            fences.lockSubjectPrefix(worker.tenantId(),fence);fences.verifyResultBinding(worker,origin.instanceRef());
            var rows=jdbc.queryForList("SELECT owner_executor_id,owner_worker_generation,execution_epoch,dispatch_attempt,status FROM agent_conversation_turn WHERE tenant_id=? AND conversation_id=? AND id=? AND direction='IN' FOR UPDATE",worker.tenantId(),frame.getLongValue("conversationId"),frame.getLongValue("turnId"));
            if(rows.size()!=1)throw new SecurityException("conversation receipt target unavailable");var row=rows.getFirst();
            if(number(row,"owner_executor_id")!=worker.executorId()
                    || (usageOnly && inherited ? number(row,"dispatch_attempt") < fence.attempt().value()
                        : number(row,"dispatch_attempt")!=fence.attempt().value())) throw new SecurityException("conversation receipt owner changed");
            if (usageOnly) {
                if (!inherited) requireOwner(row, fence);
                // The cumulative upsert and its delivery confirmation join this
                // transaction. No ACK hash, business status or session is changed.
                apply.run();
                return true;
            }
            if("CONVERSATION_TURN_ACK".equals(type)) {
                if(!Set.of("SUCCESS","FAILED","CANCELED").contains(frame.getString("status")))throw new SecurityException("invalid conversation terminal receipt");
                requireSchema();String hash=hash(frame);
                String prior=jdbc.queryForObject("SELECT managed_receipt FROM agent_conversation_turn WHERE tenant_id=? AND id=? FOR UPDATE",String.class,worker.tenantId(),frame.getLongValue("turnId"));
                if(prior!=null) {
                    var saved=JSON.parseObject(prior);
                    if(!hash.equals(saved.getString("sha256")) || !frame.getString("resultOriginCapsule").equals(saved.getString("capsule")))throw new SecurityException("conversation terminal receipt conflict");
                    replay.run();return true;
                }
                requireOwner(row,fence);
                if ("PROCESSING".equals(row.get("status"))) {
                    applyOrigin(frame.getString("resultOriginCapsule"), apply);
                } else {
                    // Answer termination can fail the business turn before its worker stops.
                    // Accept only evidence of that exact outstanding stop. Never replay business writes.
                    if (!"FAILED".equals(row.get("status")) || jdbc.update("""
                            UPDATE agent_conversation_elicitation SET next_delivery_at = NULL
                            WHERE tenant_id = ? AND conversation_id = ? AND turn_id = ?
                              AND executor_id = ? AND dispatch_attempt = ? AND managed_origin_sha256 = ?
                              AND delivery_status IN ('UNKNOWN','UNAVAILABLE') AND next_delivery_at IS NOT NULL
                            """, worker.tenantId(), frame.getLongValue("conversationId"), frame.getLongValue("turnId"),
                            worker.executorId(), frame.getIntValue("dispatchAttempt"),
                            sha(frame.getString("resultOriginCapsule"))) == 0) {
                        throw new SecurityException("unseen terminal receipt lacks committed origin");
                    }
                    replay.run();
                }
                jdbc.update("UPDATE agent_conversation_turn SET managed_receipt=? WHERE tenant_id=? AND id=?",JSON.toJSONString(Map.of("sha256",hash,"capsule",frame.getString("resultOriginCapsule"))),worker.tenantId(),frame.getLongValue("turnId"));return true;
            }
            if("CONVERSATION_ELICITATION_REPLY_ACK".equals(type)){requireOwner(row,fence);apply.run();return true;}
            var chunks=jdbc.queryForList("SELECT chunk_count,event_type,payload_fragment,managed_origin_sha256 FROM agent_conversation_turn_event WHERE tenant_id=? AND turn_id=? AND dispatch_attempt=? AND event_seq=? AND chunk_index=? FOR UPDATE",worker.tenantId(),frame.getLongValue("turnId"),frame.getIntValue("dispatchAttempt"),frame.getLongValue("eventSeq"),frame.getIntValue("chunkIndex"));
            if(!chunks.isEmpty()) {
                var chunk=chunks.getFirst();if(!sha(frame.getString("resultOriginCapsule")).equals(chunk.get("managed_origin_sha256")))throw new SecurityException("conversation chunk origin mismatch");
                if(number(chunk,"chunk_count")!=frame.getIntValue("chunkCount") || !Objects.equals(chunk.get("event_type"),frame.getString("eventType")) || !Objects.equals(chunk.get("payload_fragment"),frame.getString("payloadFragment")))throw new SecurityException("conversation chunk conflict");
                replay.run();return true;
            }
            requireOwner(row,fence);
            if("acp_elicitation_resolved".equals(frame.getString("eventType"))) {applyOrigin(frame.getString("resultOriginCapsule"),resolved);freezeChunk(worker.tenantId(),frame);replay.run();return true;}
            if(frame.getJSONObject("executionGrant")==null)throw new SecurityException("new conversation event requires live action authority");
            var grant=(com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionGrant)com.aliyun.autowonder.runtimeinstance.ManagedProtocol.decode("{\"mode\":\"managed\",\"schema\":\"executionGrant/v1\",\"payload\":"+frame.getJSONObject("executionGrant").toJSONString()+"}").payload();
            if(!fence.equals(grant.fence()))throw new SecurityException("conversation action origin mismatch");
            fences.verifyForCommit(worker,grant);fences.checkBeforeCommit(grant);
            applyOrigin(frame.getString("resultOriginCapsule"),apply);freezeChunk(worker.tenantId(),frame);return true;
        }));
    }
    private static void validateNativeUsage(JSONObject frame) {
        ManagedGenerationReceiptVerifier.nativeUsageScopes(frame.getString("resultOriginCapsule"), frame.get("nativeUsageScopes"));
        var usage = frame.getJSONObject("usage");
        if (usage == null || !("qoder".equals(usage.getString("provider")) || "qodercn".equals(usage.getString("provider"))))
            throw new SecurityException("native Qoder usage required");
        try {
            var credits = new java.math.BigDecimal(Objects.toString(usage.get("credits"), ""));
            if (credits.signum() < 0 || !Double.isFinite(credits.doubleValue()))
                throw new SecurityException("invalid native credits");
            for (String counter : List.of("inputTokens", "outputTokens", "cacheReadTokens", "cacheWriteTokens", "reasoningTokens"))
                if (usage.containsKey(counter) && new java.math.BigDecimal(Objects.toString(usage.get(counter), "")).signum() != 0)
                    throw new SecurityException("native credits receipt must not replace token counters");
        } catch (NumberFormatException invalid) { throw new SecurityException("invalid native credits"); }
    }
    private static void requireOwner(Map<String,Object> row,com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence fence) {
        if(number(row,"owner_worker_generation")!=fence.workerGeneration().value() || number(row,"execution_epoch")!=fence.executionEpoch().value())
            throw new SecurityException("conversation receipt owner changed");
    }
    private static void applyOrigin(String capsule,Runnable call){String prior=ORIGIN.get();ORIGIN.set(capsule);try{call.run();}finally{if(prior==null)ORIGIN.remove();else ORIGIN.set(prior);}}
    private void freezeChunk(long tenant,JSONObject frame){
        int count=jdbc.update("UPDATE agent_conversation_turn_event SET managed_origin_sha256=? WHERE tenant_id=? AND turn_id=? AND dispatch_attempt=? AND event_seq=? AND chunk_index=?",sha(frame.getString("resultOriginCapsule")),tenant,frame.getLongValue("turnId"),frame.getIntValue("dispatchAttempt"),frame.getLongValue("eventSeq"),frame.getIntValue("chunkIndex"));
        if(count!=1)throw new IllegalStateException("conversation event was not durably accepted");
    }
    public void freezeQuestion(long tenant,long conversation,String request,boolean inserted){
        String capsule=ORIGIN.get();if(capsule==null)return;String hash=sha(capsule);
        if(inserted){jdbc.update("UPDATE agent_conversation_elicitation SET managed_origin_sha256=? WHERE tenant_id=? AND conversation_id=? AND request_id=?",hash,tenant,conversation,request);return;}
        String prior=jdbc.queryForObject("SELECT managed_origin_sha256 FROM agent_conversation_elicitation WHERE tenant_id=? AND conversation_id=? AND request_id=?",String.class,tenant,conversation,request);
        if(!hash.equals(prior))throw new SecurityException("question origin mismatch");
    }
    public String questionCapsule(long tenant,long executor,long conversation,long turn,int attempt,String request){
        String hash=jdbc.queryForObject("SELECT managed_origin_sha256 FROM agent_conversation_elicitation WHERE tenant_id=? AND conversation_id=? AND turn_id=? AND request_id=? AND dispatch_attempt=?",String.class,tenant,conversation,turn,request,attempt);
        String authority=jdbc.queryForObject("SELECT execution_authority FROM agent_conversation_turn WHERE tenant_id=? AND conversation_id=? AND id=?",String.class,tenant,conversation,turn);
        String capsule=authority==null?null:JSON.parseObject(authority).getString("resultOriginCapsule");
        if(capsule==null || hash==null || !hash.equals(sha(capsule)))throw new SecurityException("original question origin unavailable");
        var origin=proofs.verifyResultOrigin(capsule);var fence=origin.fence();
        if(origin.instanceRef().tenantId().value()!=tenant || fence.executorId().value()!=executor || fence.conversationTurnId()==null || fence.conversationTurnId().value()!=turn || fence.attempt().value()!=attempt)throw new SecurityException("question receipt target mismatch");
        return capsule;
    }
    private static String sha(String input){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private void requireSchema(){if(!Integer.valueOf(1).equals(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_turn' AND column_name='managed_receipt'",Integer.class)))throw new IllegalStateException("managed conversation receipt schema unavailable");}
    private static long number(Map<String,Object> row,String key){return row.get(key) instanceof Number n?n.longValue():-1;}
    private static String hash(JSONObject frame){try{Map<String,Object> body=new TreeMap<>(frame);body.remove("executionGrant");body.remove("resultOriginCapsule");body.remove("storageHandoffReceipt");return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(JSON.toJSONString(canonical(body)).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static Object canonical(Object value){if(value instanceof Map<?,?> map){Map<String,Object> sorted=new TreeMap<>();map.forEach((key,item)->sorted.put(key.toString(),canonical(item)));return sorted;}if(value instanceof List<?> list)return list.stream().map(ManagedConversationReceiptService::canonical).toList();return value;}
}
