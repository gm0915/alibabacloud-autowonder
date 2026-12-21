package com.aliyun.autowonder.websocket;

import com.aliyun.autowonder.dispatch.ExecutionOwnershipService;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.TokenService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/** Deleted Workers may receive original cancellation intents, never business admission or receipt ACKs. */
@Component
public class RetiredQcaCancellation {
    public record Principal(long tenantId, long executorId, long runtimeId, long generation, String tokenRef) {
        @Override public String toString() { return "RetiredQcaPrincipal[REDACTED]"; }
    }

    private final ExecutorDao executors;
    private final TokenService tokens;
    private final ManagedCompatibilityGate gate;
    private final ExecutionOwnershipService ownership;
    private final JdbcTemplate jdbc;

    public RetiredQcaCancellation(ExecutorDao executors, TokenService tokens, ManagedCompatibilityGate gate,
                                  ExecutionOwnershipService ownership, JdbcTemplate jdbc) {
        this.executors = executors;
        this.tokens = tokens;
        this.gate = gate;
        this.ownership = ownership;
        this.jdbc = jdbc;
    }

    public Principal authenticate(long executorId, String token, String generation) {
        if (generation == null || !generation.matches("[1-9][0-9]{0,18}")) return null;
        gate.requireMode("managed");
        ExecutorDO row = executors.findDeletedQcaForCancellation(executorId);
        if (!eligible(row) || !Long.toString(row.getWorkerGeneration()).equals(generation)
                || !tokens.validate(row.getTokenRef(), token)) return null;
        return new Principal(row.getTenantId(), row.getId(), row.getRuntimeInstanceId(),
                row.getWorkerGeneration(), row.getTokenRef());
    }

    public List<String> frames(Principal principal) {
        gate.requireMode("managed");
        ExecutorDO row = executors.findDeletedQcaForCancellation(principal.executorId());
        if (!eligible(row) || !Objects.equals(row.getTenantId(), principal.tenantId())
                || !Objects.equals(row.getRuntimeInstanceId(), principal.runtimeId())
                || !Objects.equals(row.getWorkerGeneration(), principal.generation())
                || !Objects.equals(row.getTokenRef(), principal.tokenRef())) return List.of();
        var ids = jdbc.queryForList("SELECT id FROM dispatch WHERE tenant_id=? AND executor_id=? "
                        + "AND owner_worker_generation=? AND execution_epoch>0 ORDER BY id LIMIT 257",
                Long.class, principal.tenantId(), principal.executorId(), principal.generation());
        if (ids.size() > 256) throw new IllegalStateException("retired Worker cancellation inventory exceeds limit");
        var frames = new java.util.ArrayList<String>();
        for (long dispatchId : ids) {
            var fence = ownership.currentFence(principal.tenantId(), dispatchId, null);
            if (fence.executorId().value() != principal.executorId()
                    || fence.workerGeneration().value() != principal.generation()
                    || fence.dispatchId() == null || fence.dispatchId().value() != dispatchId)
                throw new SecurityException("retired Worker execution identity changed");
            if (ownership.hasAcceptedStop(principal.tenantId(), fence)) continue;
            JSONObject frame = new JSONObject(true);
            frame.put("type", "TASK_PAUSE");
            frame.put("dispatchId", dispatchId);
            frame.put("executorId", principal.executorId());
            frame.put("cancel", true);
            frame.put("executionFence", JSON.parseObject(ManagedProtocol.encode(
                    ManagedProtocol.managed("executionFence/v1", fence))).getJSONObject("payload"));
            frames.add(frame.toJSONString());
        }
        return List.copyOf(frames);
    }

    private static boolean eligible(ExecutorDO row) {
        return row != null && Integer.valueOf(1).equals(row.getIsDeleted())
                && "managed".equals(row.getManagementMode()) && "qca".equals(row.getProviderId())
                && row.getTenantId() != null && row.getRuntimeInstanceId() != null
                && row.getWorkerGeneration() != null && row.getWorkerGeneration() > 0;
    }
}
