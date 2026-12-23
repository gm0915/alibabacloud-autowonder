package com.aliyun.autowonder.websocket;

import lombok.Getter;
import javax.websocket.CloseReason;
import javax.websocket.Session;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

@Getter
public class ExecutorSession {
    private com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal managedPrincipal;
    void setManagedPrincipal(com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal value) { managedPrincipal=value; }
    private final long executorId;
    private final long agentId;
    private final long tenantId;
    private final int maxConcurrentDispatches;
    // Container IDs restart at zero while presence and closed-session markers
    // survive JVM restarts. Use one identity for the lifetime of this connection.
    private final String sessionId = java.util.UUID.randomUUID().toString();
    private final Session session;
    private final AtomicBoolean replacementRecoveryPending = new AtomicBoolean();
    private final AtomicLong heartbeatRevision = new AtomicLong();
    private java.util.function.BooleanSupplier currentBinding = () -> true;
    void setCurrentBinding(java.util.function.BooleanSupplier value) { currentBinding = value; }
    boolean isBindingCurrent() { return currentBinding.getAsBoolean(); }

    public ExecutorSession(long executorId, long agentId, long tenantId, Session session) {
        this(executorId, agentId, tenantId, 1, session);
    }

    public ExecutorSession(long executorId, long agentId, long tenantId,
            int maxConcurrentDispatches, Session session) {
        this.executorId = executorId;
        this.agentId = agentId;
        this.tenantId = tenantId;
        this.maxConcurrentDispatches = PresenceManager.normalizeCapacity(
                String.valueOf(maxConcurrentDispatches));
        this.session = session;
    }

    /** Serialize every outbound frame for this WebSocket session. */
    public void sendText(String message) throws IOException {
        if(message.contains("\"executionGrant\"") || message.contains("TASK_ADMISSION_PREPARE")) {
            var frame=com.aliyun.autowonder.json.JSON.parseObject(message);
            if("TASK_ADMISSION_PREPARE".equals(frame.getString("type"))) {
                var preparation=frame.getJSONObject("preparation");
                var fence=preparation==null?null:preparation.getJSONObject("fence");
                if(managedPrincipal==null || !java.util.Objects.equals(sessionId,frame.getString("sessionId"))
                        || fence==null || fence.getLongValue("executorId")!=executorId
                        || fence.getLongValue("workerGeneration")!=managedPrincipal.generation())
                    throw new IOException("managed preparation session or generation changed");
            }
            var grant=frame.getJSONObject("executionGrant");
            if(grant!=null) {
                var fence=grant.getJSONObject("fence");
                if(managedPrincipal==null || fence==null || fence.getLongValue("executorId")!=executorId
                        || fence.getLongValue("workerGeneration")!=managedPrincipal.generation())
                    throw new IOException("managed execution generation changed");
            }
        }
        synchronized (session) {
            if (!currentBinding.getAsBoolean()) throw new IOException("executor deleted");
            session.getBasicRemote().sendText(message);
        }
    }

    public void closeDeleted() throws IOException {
        if (managedPrincipal == null) {
            session.close();
        } else {
            session.close(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, "managed binding removed"));
        }
    }

    void markReplacementRecoveryPending() {
        replacementRecoveryPending.set(true);
    }

    public boolean consumeReplacementRecoveryPending() {
        return replacementRecoveryPending.compareAndSet(true, false);
    }

    long receivedHeartbeat() { return heartbeatRevision.incrementAndGet(); }

    boolean isLatestHeartbeat(long revision) { return heartbeatRevision.get() == revision; }
}
