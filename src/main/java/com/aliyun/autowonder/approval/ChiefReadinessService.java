package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.agent.ChiefOfStaffSetupService;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import org.springframework.stereotype.Service;

/** Readiness for intelligent discussion actions and module approval. */
@Service
public class ChiefReadinessService {

    public record Readiness(boolean ready, Long agentId, Long executorId, String reason, Long chiefAgentVersionId) {
        public Readiness(boolean ready, Long agentId, Long executorId, String reason) {
            this(ready, agentId, executorId, reason, null);
        }
    }

    private final ChiefOfStaffSetupService setupService;
    private final AgentDao agents;

    public ChiefReadinessService(ChiefOfStaffSetupService setupService, AgentDao agents) {
        this.setupService = setupService;
        this.agents = agents;
    }

    public Readiness inspect(long workspaceId) {
        ChiefOfStaffSetupService.Status status = setupService.inspect(workspaceId);
        // A current locking read avoids an older transaction snapshot authorizing a promoted Chief version.
        var agent = status.agentId() == null ? null : agents.findByIdForUpdate(workspaceId, status.agentId());
        Long version = agent == null ? null : agent.getOnlineVersionId();
        boolean ready = status.ready() && version != null;
        return new Readiness(ready, status.agentId(), status.executorId(),
                status.ready() && version == null ? "CHIEF_VERSION_MISSING" : status.readinessReason(), version);
    }

    public Readiness requireReady(long workspaceId) {
        Readiness readiness = inspect(workspaceId);
        if (!readiness.ready()) {
            throw BizException.keyed(ErrorCode.CONFLICT, "approval.error.chief_not_ready", new Object[0],
                    "Chief is not ready: " + readiness.reason());
        }
        return readiness;
    }
}
