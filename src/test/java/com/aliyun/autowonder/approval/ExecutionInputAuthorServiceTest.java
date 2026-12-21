package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.workitem.WorkitemEventDO;
import com.aliyun.autowonder.workitem.WorkitemEventDao;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ExecutionInputAuthorServiceTest {
    private final ApprovalDao approvals = mock(ApprovalDao.class);
    private final WorkitemEventDao events = mock(WorkitemEventDao.class);
    private final ExecutionInputAuthorService service = new ExecutionInputAuthorService(approvals, events);

    @Test
    void capturesEveryRealClarificationAuthorWithTheExactConfirmedContentDigest() {
        service.recordClarificationAuthors(1, 100, "confirmed\ncontent", 7L, 8L, 7L, null, 0L);
        ArgumentCaptor<WorkitemEventDO> captor = ArgumentCaptor.forClass(WorkitemEventDO.class);
        verify(events, times(2)).insert(captor.capture());
        assertEquals(java.util.List.of(7L, 8L), captor.getAllValues().stream().map(WorkitemEventDO::getActorRef).toList());
        for (WorkitemEventDO event : captor.getAllValues()) {
            assertEquals("EDIT", event.getEventType());
            assertEquals("HUMAN", event.getActorType());
            assertEquals(1L, event.getTenantId());
            assertEquals(100L, event.getWorkitemId());
            var detail = com.aliyun.autowonder.json.JSON.parseObject(event.getDetailJson());
            assertEquals("CLARIFICATION", detail.getString("inputSource"));
            assertEquals(ApprovalService.digestOf("confirmed\ncontent"), detail.getString("contentDigest"));
        }
    }

    @Test
    void actorlessLegacyMaterialDoesNotAcquireAFabricatedAuthor() {
        service.recordClarificationAuthors(1, 100, "legacy", (Long) null);
        verify(events, never()).insert(any());
    }
}
