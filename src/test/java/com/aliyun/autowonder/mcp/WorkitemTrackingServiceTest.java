package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.dispatch.DispatchRequestService;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.workitem.*;
import com.aliyun.autowonder.workitem.dto.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkitemTrackingServiceTest {
    final WorkitemDao items = mock(WorkitemDao.class);
    final WorkitemService workitems = mock(WorkitemService.class);
    final WorkitemCommentMentionDao mentions = mock(WorkitemCommentMentionDao.class);
    final DispatchRequestService requests = mock(DispatchRequestService.class);
    final WorkitemTrackingService tracker = new WorkitemTrackingService(items, workitems, mentions, requests);

    @Test void honorsItemOwnershipBeforeReadingPrivateEvidence() {
        when(items.findTenantIdById(12L)).thenReturn(3L);
        assertThrows(BizException.class, () -> tracker.track(1,12,7));
        verifyNoInteractions(workitems, mentions, requests);
    }

    @Test void separatesFormalRunsSideInteractionsMentionsAndResolvedQuestions() {
        when(items.findTenantIdById(12L)).thenReturn(1L);
        var progress = new DeliveryProgressVO();
        var formal = new DispatchAttemptVO(); formal.setDispatchId(2L); formal.setStatus("RUNNING");
        var side = new DispatchAttemptVO(); side.setDispatchId(3L); side.setStatus("SUCCEEDED"); side.setResumeMode("SIDE_INTERACTION");
        progress.setExecutions(List.of(formal,side));
        when(workitems.getDeliveryProgress(12,1)).thenReturn(progress);
        var mention = new WorkitemCommentMentionDO(); mention.setTargetType("HUMAN"); mention.setCommentId(4L);
        mention.setTargetRef(7L); mention.setDisplayNameSnapshot("产品甲");
        when(mentions.listByWorkitem(1L,12L)).thenReturn(List.of(mention));
        when(requests.list(1,12)).thenReturn(List.of(new DispatchRequestService.Request(8,2,"INPUT","q",
                new JSONObject(Map.of("message","请确认返回值")), "RESOLVED",null,null,null,false,null,null)));
        var result = tracker.track(1,12,7);
        var runs = (List<?>) result.get("executions");
        assertEquals("RUNNING", ((Map<?,?>) runs.get(0)).get("status"));
        assertEquals("SIDE_INTERACTION", ((Map<?,?>) runs.get(1)).get("resumeMode"));
        assertEquals(List.of(new WorkitemTrackingService.Mention(4,7,"产品甲")),result.get("humanMentions"));
        assertEquals("RESOLVED", ((Map<?,?>) ((List<?>)result.get("requests")).get(0)).get("status"));
    }
}
