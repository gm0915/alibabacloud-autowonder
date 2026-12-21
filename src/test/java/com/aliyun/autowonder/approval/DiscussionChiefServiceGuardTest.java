package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.conversation.AgentConversationDao;
import com.aliyun.autowonder.conversation.AgentConversationService;
import com.aliyun.autowonder.conversation.AgentConversationTurnDao;
import com.aliyun.autowonder.conversation.ConversationExecutorRouter;
import com.aliyun.autowonder.workitem.WorkitemService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DiscussionChiefServiceGuardTest {

    private static final long T = 1L;
    private static final long W = 100L;
    private static final long U = 7L;
    private static final String KEY = "key";

    private final DiscussionService discussions = mock(DiscussionService.class);
    private final WorkitemService workitems = mock(WorkitemService.class);
    private final ChiefReadinessService readiness = mock(ChiefReadinessService.class);
    private final AgentDao agentDao = mock(AgentDao.class);
    private final AgentConversationDao conversations = mock(AgentConversationDao.class);
    private final AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
    private final AgentConversationService conversationService = mock(AgentConversationService.class);
    private final ConversationExecutorRouter router = mock(ConversationExecutorRouter.class);
    private final WorkspaceDomainGuard domainGuard = mock(WorkspaceDomainGuard.class);
    private final PlatformBrandingService branding = mock(PlatformBrandingService.class);
    private final DiscussionSpec specs = mock(DiscussionSpec.class);
    private final DiscussionFiles files = mock(DiscussionFiles.class);
    private final DiscussionChiefService service = new DiscussionChiefService(discussions, workitems, readiness,
            agentDao, conversations, turns, conversationService, router, domainGuard, mock(PlatformTransactionManager.class),
            branding, specs, files);

    private final DiscussionDao.DiscussionRow row =
            new DiscussionDao.DiscussionRow(10L, T, W, KEY, "OPEN", 1L, null, null, U, null);
    private final DiscussionDao.WorkitemState workitem =
            new DiscussionDao.WorkitemState(W, "t", "c", "IN_PROGRESS", "code", "name", 3L, 7L, 7L);

    @BeforeEach
    void setUp() {
        when(discussions.requireWritable(T, U, KEY)).thenReturn(row);
        when(readiness.requireReady(T)).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L));
        AgentDO chief = new AgentDO();
        chief.setId(3L);
        chief.setTenantId(T);
        chief.setOnlineVersionId(30L);
        when(agentDao.findById(3L)).thenReturn(chief);
    }

    @Test
    void rejectsUnsupportedOrMismatchedActions() {
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.ask(T, U, KEY, "BOGUS")).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.ask(T, U, KEY, "REPLY")).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.ask(T, U, KEY, "SYNC_COMMENT", 5L)).getCode());
    }

    @Test
    void requiresAReadyChiefAgentAndAnExistingWorkitem() {
        when(agentDao.findById(3L)).thenReturn(null);
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.ask(T, U, KEY, "SCOPE")).getCode());

        AgentDO chief = new AgentDO();
        chief.setId(3L);
        chief.setTenantId(T);
        chief.setOnlineVersionId(30L);
        when(agentDao.findById(3L)).thenReturn(chief);
        when(discussions.workitemState(T, W)).thenReturn(null);
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.ask(T, U, KEY, "SCOPE")).getCode());
    }

    @Test
    void rejectsAStaleChiefMentionSource() {
        when(discussions.workitemState(T, W)).thenReturn(workitem);
        when(discussions.rawMessage(T, U, KEY, 55L)).thenReturn(null);
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.ask(T, U, KEY, "REPLY", 55L)).getCode());
    }

    @Test
    void returnsTheExistingChiefResultForACurrentMention() {
        when(discussions.workitemState(T, W)).thenReturn(workitem);
        String hash = DiscussionService.contentHash(workitem);
        var source = new DiscussionDao.MessageRow(55L, 10L, "HUMAN", U, "TEXT", "q", null, null, "c55",
                new java.sql.Timestamp(1), null, 1L, "[]", DiscussionChiefService.REPLY, null, hash);
        when(discussions.rawMessage(T, U, KEY, 55L)).thenReturn(source);
        var view = new DiscussionService.MessageView(55L, "HUMAN", U, "TEXT", "q", null, null, "c55", 1L, false,
                List.of(new DiscussionService.Mention("CHIEF", 3L)), DiscussionChiefService.REPLY);
        when(discussions.message(T, U, KEY, 55L)).thenReturn(view);
        when(discussions.chiefResult(eq(10L), eq("discussion-chief:100:message:55:REPLY"))).thenReturn(view);

        assertNotNull(service.ask(T, U, KEY, "REPLY", 55L));
    }
}
