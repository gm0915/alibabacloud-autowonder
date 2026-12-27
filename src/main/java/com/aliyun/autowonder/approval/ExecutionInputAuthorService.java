package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.workitem.WorkitemEventDO;
import com.aliyun.autowonder.workitem.WorkitemEventDao;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.Map;

/** Server-authenticated provenance for material that historically had no author column. */
@Service
public class ExecutionInputAuthorService {
    private final ApprovalDao approvals;
    private final WorkitemEventDao events;

    public ExecutionInputAuthorService(ApprovalDao approvals, WorkitemEventDao events) {
        this.approvals = approvals;
        this.events = events;
    }

    public void beginClarificationChange(long tenantId, long workitemId) {
        approvals.lockWorkitem(tenantId, workitemId);
    }

    public void recordClarificationAuthors(long tenantId, long workitemId, String contentMd, Long... userIds) {
        for (Long userId : new LinkedHashSet<>(java.util.Arrays.asList(userIds))) {
            if (userId == null || userId <= 0) continue;
            WorkitemEventDO event = new WorkitemEventDO();
            event.setTenantId(tenantId);
            event.setWorkitemId(workitemId);
            event.setEventType("EDIT");
            event.setActorType("HUMAN");
            event.setActorRef(userId);
            event.setDetailJson(com.aliyun.autowonder.json.JSON.toJSONString(Map.of(
                    "inputSource", "CLARIFICATION", "contentDigest", ApprovalService.digestOf(contentMd == null ? "" : contentMd))));
            events.insert(event);
        }
    }
}
