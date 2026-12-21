package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static com.aliyun.autowonder.approval.LocalDiscussionAgentService.Client;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class DiscussionInviteControllerTest {

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    private static void context(long workspaceId, long userId) {
        AutoWonderContext.get().setCurrentWorkspaceId(workspaceId);
        AutoWonderContext.get().setUserId(userId);
    }

    @Test
    void issueBindsCurrentWorkspaceUserAndClientWithoutCaching() {
        var agents = mock(LocalDiscussionAgentService.class);
        var controller = new DiscussionInviteController(agents);
        context(100L, 7L);
        var invite = new LocalDiscussionAgentService.Invite(
                "/api/cli/discussions/k/messages", "awchat_CODEX_7_" + "a".repeat(64), 123L);
        when(agents.issue(100L, 10L, 7L, Client.CODEX)).thenReturn(invite);

        var response = controller.issue(10L, Client.CODEX);

        assertSame(invite, response.getBody().getData());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        verify(agents).issue(100L, 10L, 7L, Client.CODEX);
        verifyNoMoreInteractions(agents);
    }

    @Test
    void issuePropagatesMembershipRefusalWithoutIssuingAGrant() {
        var agents = mock(LocalDiscussionAgentService.class);
        var controller = new DiscussionInviteController(agents);
        context(100L, 7L);
        doThrow(new BizException(ErrorCode.NO_PERMISSION)).when(agents).issue(100L, 10L, 7L, Client.QODER);

        BizException failure = assertThrows(BizException.class, () -> controller.issue(10L, Client.QODER));

        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());
        verify(agents).issue(100L, 10L, 7L, Client.QODER);
        verifyNoMoreInteractions(agents);
    }

    @Test
    void revokeDelegatesWithCurrentActorAndReturnsTrue() {
        var agents = mock(LocalDiscussionAgentService.class);
        var controller = new DiscussionInviteController(agents);
        context(100L, 7L);

        var result = controller.revoke(10L, Client.QODER);

        assertTrue(result.getData());
        verify(agents).revoke(100L, 10L, 7L, Client.QODER);
        verifyNoMoreInteractions(agents);
    }
}
