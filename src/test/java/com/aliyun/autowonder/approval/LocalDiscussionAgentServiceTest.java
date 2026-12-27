package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import com.aliyun.autowonder.workspace.WorkspaceMemberDO;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.*;

import static com.aliyun.autowonder.approval.LocalDiscussionAgentService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalDiscussionAgentServiceTest {
    private static final String KEY = "a".repeat(32);
    private final DiscussionService discussions = mock(DiscussionService.class);
    private final DiscussionDao dao = mock(DiscussionDao.class);
    private final WorkspaceMemberDao members = mock(WorkspaceMemberDao.class);
    private final WorkspaceDao workspaces = mock(WorkspaceDao.class);
    private final RedisManager redis = mock(RedisManager.class);
    private final WorkspaceMemberDO member = new WorkspaceMemberDO();
    private final LocalDiscussionAgentService service = new LocalDiscussionAgentService(discussions, dao, members, workspaces, redis);
    private final LocalDiscussionAgentController http = new LocalDiscussionAgentController(service);
    private final Map<String, String> cache = new HashMap<>();

    @BeforeEach void setup() {
        var row = row(1);
        when(discussions.ensure(1, 10, 7)).thenReturn(row);
        when(discussions.requireWritable(1, 7, KEY)).thenReturn(row);
        when(dao.findByWorkitem(1, 10)).thenReturn(row);
        when(dao.localAgentParticipant(3, 7)).thenReturn(31L);
        member.setAccessLevel("READ_WRITE");
        member.setIsDeleted(0);
        member.setStatus(0);
        when(members.findByWorkspaceAndUser(1L, 7L)).thenReturn(member);
        when(workspaces.countUsable(1L)).thenReturn(1L);
        doAnswer(i -> cache.put(i.getArgument(0), i.getArgument(1))).when(redis).setWithExpire(anyString(), anyString(), anyLong());
        when(redis.getString(anyString())).thenAnswer(i -> cache.get((String) i.getArgument(0)));
        when(redis.del(anyString())).thenAnswer(i -> cache.remove((String)i.getArgument(0)) == null ? 0L : 1L);
    }

    private DiscussionDao.DiscussionRow row(long version) {
        return new DiscussionDao.DiscussionRow(3, 1, 10, KEY, "OPEN", version, null, null, 7, null);
    }

    private String issue(Client client) {
        var invite = service.issue(1, 10, 7, client);
        assertEquals("/api/cli/discussions/" + KEY + "/messages", invite.path());
        assertFalse(cache.toString().contains(invite.token()));
        assertFalse(invite.toString().contains(invite.token()));
        return "Bearer " + invite.token();
    }

    @Test void grantsThreeDaysFromIssuanceInBothRedisAndTheResponse() {
        for (Client client : Client.values()) {
            long before = System.currentTimeMillis();
            var invite = service.issue(1, 10, 7, client);
            long after = System.currentTimeMillis();
            String slot = "aw:discussion:local:" + KEY + ":7:" + client;
            verify(redis).setWithExpire(eq(slot), anyString(), eq(259_200L));
            assertTrue(invite.expiresAt() >= before + 259_200_000L);
            assertTrue(invite.expiresAt() <= after + 259_200_000L);
            assertEquals(invite.expiresAt(), JSON.parseObject(cache.get(slot), Grant.class).expiresAt());
        }
    }

    @Test void personalMcpDoesNotExposeSecretsOrReuseAnotherConnectionOrHttpGrant() {
        String bearer = issue(Client.CODEX);
        assertThrows(BizException.class, () -> service.readMcp(1, 7, 55, KEY, Client.CODEX, null));
        long start = System.currentTimeMillis();
        var session = service.joinMcp(1, 7, 55, KEY, Client.CODEX);
        assertTrue(session.expiresAt() >= start + 259_200_000L);
        assertEquals(session, service.joinMcp(1, 7, 55, KEY, Client.CODEX));
        verify(discussions, times(2)).join(1, 7, KEY);
        verify(redis, times(1)).setWithExpire(startsWith("aw:discussion:mcp:"), anyString(), eq(259_200L));
        assertFalse(JSON.toJSONString(session).toLowerCase(Locale.ROOT).matches(".*(token|digest|bearer).*"));
        assertThrows(BizException.class, () -> service.readMcp(1, 7, 56, KEY, Client.CODEX, null));
        assertThrows(BizException.class, () -> service.readMcp(1, 7, 55, KEY, Client.QODER, null));
        assertEquals(10, service.readMcp(1, 7, 55, KEY, Client.CODEX, null).workitemId());
        assertEquals(200, http.read(KEY, bearer, null).getStatusCodeValue());
        member.setAccessLevel("READ_ONLY");
        assertThrows(BizException.class, () -> service.readMcp(1, 7, 55, KEY, Client.CODEX, null));
        member.setAccessLevel("READ_WRITE");
        when(discussions.requireWritable(1, 7, KEY)).thenReturn(row(2));
        assertThrows(BizException.class, () -> service.readMcp(1, 7, 55, KEY, Client.CODEX, null));
        var refreshed = service.joinMcp(1, 7, 55, KEY, Client.CODEX);
        cache.clear();
        assertThrows(BizException.class, () -> service.readMcp(1, 7, 55, KEY, refreshed.client(), null));
    }

    @Test void mcpUsesLocalSenderAndDeduplicatesWhileKeepingCredentialsOutOfChat() {
        service.joinMcp(1, 7, 55, KEY, Client.QODER);
        var post = new Post("hello", null, "retry");
        var saved = new DiscussionDao.MessageRow(9, 3, "LOCAL_QODER", 7, "TEXT", post.content(), null, null, "x",
                new Timestamp(1), null);
        when(dao.findMessageByClientId(eq(3L), anyString())).thenReturn(null, saved, saved);
        when(dao.insertMessageIfOpen(eq(1L), eq(3L), eq("LOCAL_QODER"), eq(7L), eq("TEXT"), eq(post.content()),
                isNull(), isNull(), anyString(), eq(1L))).thenReturn(1);
        assertEquals(9, service.postMcp(1, 7, 55, KEY, Client.QODER, post).id());
        assertEquals(9, service.postMcp(1, 7, 55, KEY, Client.QODER, post).id());
        verify(redis).exIncrBy(anyString(), eq(1L), eq(60L));
        assertThrows(BizException.class, () -> service.postMcp(1, 7, 55, KEY, Client.QODER,
                new Post("awmcp_" + "a".repeat(43), null, "oops")));
    }

    @Test void rejectsOtherRoomsMalformedExpiredRotatedAndRevokedCredentials() {
        var qoder = issue(Client.QODER);
        var original = issue(Client.CODEX);
        var fresh = issue(Client.CODEX);
        for (String bad : List.of("", "Bearer awmcp_bad", original, fresh + "x", fresh.replace("CODEX", "QODER"))) {
            assertEquals(401, http.read(KEY, bad, null).getStatusCodeValue());
        }
        assertEquals(401, http.read("b".repeat(32), fresh, null).getStatusCodeValue());
        assertEquals(200, http.read(KEY, fresh, null).getStatusCodeValue());
        service.revoke(1, 10, 7, Client.CODEX);
        assertEquals(401, http.read(KEY, fresh, null).getStatusCodeValue());
        assertEquals(200, http.read(KEY, qoder, null).getStatusCodeValue());
        cache.replaceAll((k, v) -> JSON.toJSONString(new Grant(1, 31, 1, 1, JSON.parseObject(v, Grant.class).digest())));
        var error = assertThrows(BizException.class, () -> service.read(KEY, qoder, null));
        assertEquals("Temporary access is no longer valid. Select “Join via MCP” on the discussion page.",
                SystemMessages.render(error.getMessageKey(), null, error.getMessage(), Locale.US));
        assertEquals("临时访问已失效，请在讨论页选择「通过 MCP 参与」。",
                SystemMessages.render(error.getMessageKey(), null, error.getMessage(), Locale.CHINA));
    }

    @Test void rechecksWorkspaceRoleMembershipAndDiscussionGeneration() {
        var bearer = issue(Client.CODEX);
        member.setAccessLevel("READ_ONLY");
        assertEquals(403, http.read(KEY, bearer, null).getStatusCodeValue());
        member.setAccessLevel("READ_WRITE");
        member.setReadOnlyDomains("[\"APPROVAL\"]");
        assertEquals(403, http.post(KEY, bearer, new Post("hello", null, "abc")).getStatusCodeValue());
        member.setReadOnlyDomains(null);
        when(dao.localAgentParticipant(3, 7)).thenReturn(32L);
        assertEquals(401, http.read(KEY, bearer, null).getStatusCodeValue());
        when(dao.localAgentParticipant(3, 7)).thenReturn(31L);
        when(discussions.requireWritable(1, 7, KEY)).thenReturn(row(2));
        assertEquals(401, http.read(KEY, bearer, null).getStatusCodeValue());
    }

    @Test void readsInOrderWithoutLeakingRevokedTextOrAttachmentReferences() {
        var bearer = issue(Client.CODEX);
        var first = new DiscussionDao.MessageRow(9L, 3L, "HUMAN", 7L, "TEXT", "原文", null, "[123]", "a",
                new Timestamp(1), null);
        var removed = new DiscussionDao.MessageRow(10L, 3L, "HUMAN", 7L, "TEXT", "secret", null, null, "b",
                new Timestamp(2), new Timestamp(3));
        when(dao.listMessages(3, null, 50)).thenReturn(List.of(removed, first));
        var page = service.read(KEY, bearer, null);
        assertEquals(10, page.nextAfterId());
        assertEquals(List.of("原文"), page.messages().stream().map(Line::content).toList());
        assertFalse(JSON.toJSONString(page).contains("[123]"));
        assertEquals(10, service.read(KEY, bearer, 10L).nextAfterId());
        verify(dao).listMessagesAfter(3, 10, 51);
    }

    @Test void onlyAppendsTextUnderTheDelegatedIdentityAndDeduplicatesRetries() {
        var bearer = issue(Client.QODER);
        var post = new Post("@Chief hello", null, "repeat");
        var saved = new DiscussionDao.MessageRow(9, 3, "LOCAL_QODER", 7, "TEXT", post.content(), null, null, "x",
                new Timestamp(1), null);
        when(dao.findMessageByClientId(eq(3L), anyString())).thenReturn(null, saved, saved);
        when(dao.insertMessageIfOpen(eq(1L), eq(3L), eq("LOCAL_QODER"), eq(7L), eq("TEXT"), eq(post.content()),
                isNull(), isNull(), anyString(), eq(1L))).thenReturn(1);
        assertEquals(9, service.post(KEY, bearer, post).id());
        assertEquals(9, service.post(KEY, bearer, post).id());
        assertEquals(409, http.post(KEY, bearer, new Post("other", null, "repeat")).getStatusCodeValue());
        assertEquals(400, http.post(KEY, bearer, new Post(bearer, null, "oops")).getStatusCodeValue());
        verify(redis).exIncrBy(anyString(), eq(1L), eq(60L));
    }

    @Test void issueRequiresAnActiveWritableMemberWithApprovalDomainAccess() {
        when(dao.localAgentParticipant(3, 7)).thenReturn(null);
        assertNoPermission();
        when(dao.localAgentParticipant(3, 7)).thenReturn(31L);

        when(workspaces.countUsable(1L)).thenReturn(0L);
        assertNoPermission();
        when(workspaces.countUsable(1L)).thenReturn(1L);

        when(members.findByWorkspaceAndUser(1L, 7L)).thenReturn(null);
        assertNoPermission();
        when(members.findByWorkspaceAndUser(1L, 7L)).thenReturn(member);

        member.setStatus(1);
        assertNoPermission();
        member.setStatus(0);

        member.setIsDeleted(1);
        assertNoPermission();
        member.setIsDeleted(0);

        member.setAccessLevel("READ_ONLY");
        assertNoPermission();

        member.setAccessLevel("READ_WRITE");
        member.setForbiddenDomains("[\"APPROVAL\"]");
        assertNoPermission();
        member.setForbiddenDomains(null);

        member.setReadOnlyDomains("[\"APPROVAL\"]");
        assertNoPermission();

        member.setAccessLevel("ADMIN");
        assertDoesNotThrow(() -> service.issue(1, 10, 7, Client.QODER));

        member.setAccessLevel("READ_WRITE");
        member.setReadOnlyDomains(null);
    }

    private void assertNoPermission() {
        BizException failure = assertThrows(BizException.class, () -> service.issue(1, 10, 7, Client.QODER));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());
    }

    @Test void revokeWithoutADiscussionLeavesNoGrantBehind() {
        when(dao.findByWorkitem(1, 10)).thenReturn(null);

        service.revoke(1, 10, 7, Client.CODEX);

        verify(dao, never()).lockById(anyLong());
        verify(redis, never()).del(anyString());
    }

    @Test void postRejectsMalformedRateLimitedAndRacedMessages() {
        var bearer = issue(Client.QODER);
        for (String content : new String[]{null, "   ", "x".repeat(16001)}) {
            BizException failure = assertThrows(BizException.class,
                    () -> service.post(KEY, bearer, new Post(content, null, "cid")));
            assertEquals(ErrorCode.PARAM_INVALID.getCode(), failure.getCode());
        }
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", null, null))).getCode());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", null, "bad id!"))).getCode());

        when(dao.findMessageByClientId(eq(3L), anyString())).thenReturn(null);
        when(dao.findMessageInDiscussion(3, 77L)).thenReturn(null);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", 77L, "cid"))).getCode());

        when(dao.findMessageInDiscussion(3, 77L)).thenReturn(new DiscussionDao.MessageRow(77, 3, "HUMAN", 7,
                "TEXT", "parent", null, null, "p", new Timestamp(1), new Timestamp(2)));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", 77L, "cid"))).getCode());

        when(redis.exIncrBy(anyString(), eq(1L), eq(60L))).thenReturn(31L);
        assertEquals(ErrorCode.RATE_LIMITED.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", null, "cid"))).getCode());

        when(redis.exIncrBy(anyString(), eq(1L), eq(60L))).thenReturn(1L);
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong())).thenReturn(0);
        assertEquals(ErrorCode.UNAUTHORIZED.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", null, "cid"))).getCode());
    }

    @Test void postDeduplicatesIdenticalRetryAndRejectsForgedOrRevokedReplays() {
        var bearer = issue(Client.QODER);
        when(dao.findMessageByClientId(eq(3L), anyString())).thenReturn(new DiscussionDao.MessageRow(9, 3,
                "LOCAL_QODER", 7, "TEXT", "hello", null, null, "x", new Timestamp(1), null));
        assertEquals(9, service.post(KEY, bearer, new Post("hello", null, "rid")).id());

        when(dao.findMessageByClientId(eq(3L), anyString())).thenReturn(new DiscussionDao.MessageRow(9, 3,
                "LOCAL_QODER", 7, "TEXT", "hello", null, null, "x", new Timestamp(1), new Timestamp(2)));
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", null, "rid"))).getCode());

        when(dao.findMessageByClientId(eq(3L), anyString())).thenReturn(new DiscussionDao.MessageRow(9, 3,
                "LOCAL_QODER", 8, "TEXT", "hello", null, null, "x", new Timestamp(1), null));
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(KEY, bearer, new Post("hello", null, "rid"))).getCode());
    }

    @Test void negativeCursorsAreRejected() {
        var bearer = issue(Client.QODER);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.read(KEY, bearer, -1L)).getCode());
    }

    @Test void localTypePredicateOnlyMatchesLocalClients() {
        assertTrue(LocalDiscussionAgentService.isLocal("LOCAL_QODER"));
        assertTrue(LocalDiscussionAgentService.isLocal("LOCAL_CODEX"));
        assertFalse(LocalDiscussionAgentService.isLocal("HUMAN"));
        assertFalse(LocalDiscussionAgentService.isLocal(null));
    }

    @Test void staleCrossBindingMcpGrantsAreReplacedOnJoin() {
        long future = System.currentTimeMillis() + 60_000;
        String slot = "aw:discussion:mcp:1:" + KEY + ":7:55:CODEX";
        for (Grant stale : List.of(
                new Grant(2, 31, 1, future, "d"),
                new Grant(1, 99, 1, future, "d"),
                new Grant(1, 31, 2, future, "d"),
                new Grant(1, 31, 1, 1, "d"))) {
            cache.clear();
            cache.put(slot, JSON.toJSONString(stale));
            var session = service.joinMcp(1, 7, 55, KEY, Client.CODEX);
            assertEquals(10, session.workitemId());
        }
        verify(redis, times(4)).setWithExpire(startsWith("aw:discussion:mcp:"), anyString(), eq(259_200L));
    }

    @Test void readsDropSystemAndEmptyMessagesButKeepOrder() {
        var bearer = issue(Client.CODEX);
        when(dao.listMessages(3, null, 50)).thenReturn(List.of(
                new DiscussionDao.MessageRow(12L, 3L, "SYSTEM", 0L, "SYSTEM", "event", null, null, "s", new Timestamp(3), null),
                new DiscussionDao.MessageRow(11L, 3L, "HUMAN", 7L, "TEXT", null, null, null, "n", new Timestamp(2), null),
                new DiscussionDao.MessageRow(10L, 3L, "HUMAN", 7L, "TEXT", "hi", null, null, "h", new Timestamp(1), null)));

        var page = service.read(KEY, bearer, null);

        assertEquals(List.of("hi"), page.messages().stream().map(Line::content).toList());
        assertEquals(12, page.nextAfterId());
    }
}
