package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.workitem.DeliveryRestartStore;
import com.aliyun.autowonder.workitem.WorkitemClassificationEvaluator;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.WorkitemService;
import com.aliyun.autowonder.workitem.dto.WorkitemVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** First delivery only: a scheduler must never turn a repeated start into a reassignment/restart. */
@Service
public class WorkitemStartService {
    private final WorkitemDao items;
    private final DispatchDao dispatches;
    private final WorkitemService workitems;
    private final DeliveryRestartStore delivery;

    public WorkitemStartService(WorkitemDao items, DispatchDao dispatches, WorkitemService workitems,
                        DeliveryRestartStore delivery) {
        this.items = items;
        this.dispatches = dispatches;
        this.workitems = workitems;
        this.delivery = delivery;
    }

    public record StartResult(boolean started, String reason, WorkitemVO workitem) {}

    @Transactional
    public StartResult start(long workspaceId, long workitemId, long squadId, long agentId, long userId) {
        if (workspaceId <= 0 || workitemId <= 0 || squadId <= 0 || agentId <= 0) {
            throw new BizException(ErrorCode.MCP_TOOL_ARGUMENT_INVALID);
        }
        // Serialize competing starts before testing the SDLC binding. assign() alone can restart delivery.
        var item = items.findByIdForUpdate(workitemId, workspaceId);
        if (item == null || !Long.valueOf(workspaceId).equals(item.getTenantId())) {
            throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        }
        var current = workitems.get(workitemId);
        if (WorkitemClassificationEvaluator.isFinishedCategory(current.getStatusCategory())) {
            throw BizException.keyed(ErrorCode.CONFLICT, "mcp.workitem_view.start_finished", null,
                    "Cannot start a completed or canceled workitem");
        }
        if (delivery.closed(workspaceId, workitemId)) {
            throw new BizException(ErrorCode.WORKITEM_DELIVERY_CLOSED);
        }
        if (item.getScheduledStartAt() != null) {
            return new StartResult(false, "ALREADY_SCHEDULED", current);
        }
        if (item.getCurrentStepId() != null
                || !dispatches.listByWorkitem(workspaceId, workitemId).isEmpty()) {
            return new StartResult(false, "ALREADY_STARTED", current);
        }
        boolean prepared = "AGENT".equals(item.getAssigneeType())
                && Long.valueOf(agentId).equals(item.getAssigneeRef()) && item.getSdlcId() != null;
        if ("AGENT".equals(item.getAssigneeType()) && item.getAssigneeRef() != null && !prepared) {
            return new StartResult(false, "ALREADY_ASSIGNED", current);
        }
        if (item.getSdlcId() != null && !prepared) {
            return new StartResult(false, "ALREADY_STARTED", current);
        }
        // Preparation freezes the selected workflow before approval. Starting must retain that
        // exact selection instead of resolving a possibly changed worker default.
        var assigned = workitems.assign(workitemId, "AGENT", agentId,
                prepared ? item.getSdlcId() : null, squadId, workspaceId, userId);
        return new StartResult(true, "START_REQUESTED", assigned);
    }
}
