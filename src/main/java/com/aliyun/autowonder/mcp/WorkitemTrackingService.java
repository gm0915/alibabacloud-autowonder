package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.DispatchRequestService;
import com.aliyun.autowonder.workitem.WorkitemCommentMentionDao;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.WorkitemService;
import com.aliyun.autowonder.workitem.dto.DispatchAttemptVO;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Service
class WorkitemTrackingService {
    private final WorkitemDao items;
    private final WorkitemService workitems;
    private final WorkitemCommentMentionDao mentions;
    private final DispatchRequestService requests;

    WorkitemTrackingService(WorkitemDao items,
                            WorkitemService workitems, WorkitemCommentMentionDao mentions, DispatchRequestService requests) {
        this.items = items;
        this.workitems = workitems;
        this.mentions = mentions;
        this.requests = requests;
    }

    record Mention(long commentId, long userId, String displayName) {}

    Map<String, Object> track(long workspaceId, long workitemId, long viewerUserId) {
        if (!Objects.equals(items.findTenantIdById(workitemId), workspaceId)) {
            throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        }
        var progress = workitems.getDeliveryProgress(workitemId, workspaceId);
        var humanMentions = mentions.listByWorkitem(workspaceId, workitemId).stream()
                .filter(m -> "HUMAN".equals(m.getTargetType()))
                .map(m -> new Mention(m.getCommentId(), m.getTargetRef(), m.getDisplayNameSnapshot())).toList();
        var recentRequests = requests.list(workspaceId, workitemId);
        var questions = recentRequests.stream().map(request -> {
            var body = request.body();
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("requestId", request.id());
            fields.put("dispatchId", request.dispatchId());
            fields.put("kind", request.kind());
            fields.put("status", request.status());
            fields.put("expiresAt", request.expiresAt());
            fields.put("stepName", body.get("stepName"));
            fields.put("message", body.get("message"));
            fields.put("approvers", body.get("approvers"));
            return fields;
        }).toList();
        return Map.of("viewerUserId", viewerUserId, "executions", progress.getExecutions().stream()
                        .map(WorkitemTrackingService::execution).toList(),
                "humanMentions", humanMentions, "requests", questions, "requestHistoryMayBeIncomplete", recentRequests.size() == 100);
    }

    private static Map<String, Object> execution(DispatchAttemptVO attempt) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("dispatchId", attempt.getDispatchId());
        fields.put("status", attempt.getStatus());
        fields.put("resumeMode", attempt.getResumeMode());
        fields.put("agentName", attempt.getAgentName());
        fields.put("startedAt", attempt.getStartedAt());
        fields.put("endedAt", attempt.getEndedAt());
        fields.put("durationMs", attempt.getDurationMs());
        fields.put("stepTimings", attempt.getStepTimings());
        fields.put("waitingReason", attempt.getWaitingReason());
        fields.put("error", attempt.getError());
        return fields;
    }
}
