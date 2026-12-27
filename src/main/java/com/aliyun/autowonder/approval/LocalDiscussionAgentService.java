package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

import static com.aliyun.autowonder.approval.DiscussionDao.*;

/** Short-lived text-only delegations. Never authenticate a local agent as a workspace session. */
@Service
public class LocalDiscussionAgentService {
    public enum Client { QODER, CODEX }
    public record Invite(String path, String token, long expiresAt) {
        @Override public String toString() { return "Invite[redacted]"; }
    }
    public record McpSession(long workitemId, String discussionKey, Client client, long expiresAt) {}
    public record Post(String content, Long replyToId, String clientMsgId) {}
    public record Line(long id, String senderType, long senderId, String content, Long replyToId, long createdAt) {}
    public record Page(long workitemId, List<Line> messages, long nextAfterId, boolean hasMore) {}
    record Grant(long workspace, long participant, long lifecycle, long expiresAt, String digest) {}
    private record Actor(DiscussionRow row, long owner, Client client, String slot, String grantDigest) {}

    private static final Pattern AUTH = Pattern.compile("Bearer awchat_(QODER|CODEX)_([1-9][0-9]{0,17})_([a-f0-9]{64})");
    private static final Duration TTL = Duration.ofDays(3);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int PAGE_SIZE = 50;
    private final DiscussionService discussions;
    private final DiscussionDao dao;
    private final WorkspaceMemberDao members;
    private final WorkspaceDao workspaces;
    private final RedisManager redis;

    public LocalDiscussionAgentService(DiscussionService discussions, DiscussionDao dao, WorkspaceMemberDao members,
                                       WorkspaceDao workspaces, RedisManager redis) {
        this.discussions = discussions;
        this.dao = dao;
        this.members = members;
        this.workspaces = workspaces;
        this.redis = redis;
    }

    static boolean isLocal(String type) {
        return "LOCAL_QODER".equals(type) || "LOCAL_CODEX".equals(type);
    }

    private static String slot(String key, long user, Client client) {
        return "aw:discussion:local:" + key + ":" + user + ":" + client;
    }

    @Transactional
    public Invite issue(long workspace, long workitem, long user, Client client) {
        var discussion = discussions.ensure(workspace, workitem, user);
        var row = discussions.requireWritable(workspace, user, discussion.discussionKey());
        long participant = checkMember(row, user);
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = "awchat_" + client + "_" + user + "_" + HexFormat.of().formatHex(random);
        var grant = new Grant(workspace, participant, row.lifecycleVersion(), System.currentTimeMillis() + TTL.toMillis(),
                DiscussionService.sha256(token));
        redis.setWithExpire(slot(row.discussionKey(), user, client), JSON.toJSONString(grant), TTL.toSeconds());
        return new Invite("/api/cli/discussions/" + row.discussionKey() + "/messages", token, grant.expiresAt());
    }

    @Transactional
    public void revoke(long workspace, long workitem, long user, Client client) {
        var row = dao.findByWorkitem(workspace, workitem);
        if (row != null) {
            dao.lockById(row.id());
            redis.del(slot(row.discussionKey(), user, client));
        }
    }

    private long checkMember(DiscussionRow row, long user) {
        var member = members.findByWorkspaceAndUser(row.tenantId(), user);
        Long participant = dao.localAgentParticipant(row.id(), user);
        if (participant == null || workspaces.countUsable(row.tenantId()) == 0 || member == null
                || !Integer.valueOf(0).equals(member.getStatus()) || !Integer.valueOf(0).equals(member.getIsDeleted())
                || !("ADMIN".equals(member.getAccessLevel()) || "READ_WRITE".equals(member.getAccessLevel()))
                || WorkspaceDomain.fromJson(member.getForbiddenDomains()).contains(WorkspaceDomain.APPROVAL)
                || (!"ADMIN".equals(member.getAccessLevel())
                    && WorkspaceDomain.fromJson(member.getReadOnlyDomains()).contains(WorkspaceDomain.APPROVAL))) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        return participant;
    }

    private Actor authenticate(String key, String authorization) {
        var match = AUTH.matcher(authorization == null ? "" : authorization);
        if (!match.matches()) throw unauthorized();
        Client client = Client.valueOf(match.group(1));
        long user = Long.parseLong(match.group(2));
        String slot = slot(key, user, client);
        String value = redis.getString(slot);
        if (value == null) throw unauthorized();
        Grant grant = JSON.parseObject(value, Grant.class);
        if (grant == null || !MessageDigest.isEqual(DiscussionService.sha256(authorization.substring(7)).getBytes(StandardCharsets.US_ASCII),
                grant.digest().getBytes(StandardCharsets.US_ASCII))) throw unauthorized();
        var row = discussions.requireWritable(grant.workspace(), user, key);
        // Check again under the same discussion lock used to rotate and revoke invites.
        if (row.lifecycleVersion() != grant.lifecycle() || checkMember(row, user) != grant.participant()
                || grant.expiresAt() <= System.currentTimeMillis() || !value.equals(redis.getString(slot))) {
            throw unauthorized();
        }
        return new Actor(row, user, client, slot, grant.digest());
    }

    // MCP already authenticates the user. Bind the participation window to that credential,
    // never expose a second bearer or overwrite the independent HTTP invite.
    private static String mcpSlot(long workspace, long user, long tokenId, String key, Client client) {
        return "aw:discussion:mcp:" + workspace + ":" + key + ":" + user + ":" + tokenId + ":" + client;
    }

    @Transactional
    public McpSession joinMcp(long workspace, long user, long tokenId, String key, Client client) {
        discussions.join(workspace, user, key);
        var row = discussions.requireWritable(workspace, user, key);
        long participant = checkMember(row, user);
        String slot = mcpSlot(workspace, user, tokenId, key, client);
        Grant grant = activeMcpGrant(slot, row, participant);
        if (grant == null) {
            grant = new Grant(workspace, participant, row.lifecycleVersion(), System.currentTimeMillis() + TTL.toMillis(),
                    DiscussionService.sha256(slot + ":" + UUID.randomUUID()));
            redis.setWithExpire(slot, JSON.toJSONString(grant), TTL.toSeconds());
        }
        return new McpSession(row.workitemId(), key, client, grant.expiresAt());
    }

    private Grant activeMcpGrant(String slot, DiscussionRow row, long participant) {
        String value = redis.getString(slot);
        if (value == null) return null;
        Grant grant = JSON.parseObject(value, Grant.class);
        return grant != null && grant.workspace() == row.tenantId() && grant.participant() == participant
                && grant.lifecycle() == row.lifecycleVersion() && grant.expiresAt() > System.currentTimeMillis()
                ? grant : null;
    }

    private Actor mcpActor(long workspace, long user, long tokenId, String key, Client client) {
        var row = discussions.requireWritable(workspace, user, key);
        String slot = mcpSlot(workspace, user, tokenId, key, client);
        Grant grant = activeMcpGrant(slot, row, checkMember(row, user));
        if (grant == null) throw BizException.keyed(ErrorCode.NO_PERMISSION, "mcp.discussion.join_required",
                null, "MCP discussion membership expired or missing");
        return new Actor(row, user, client, slot, grant.digest());
    }

    @Transactional
    public Page readMcp(long workspace, long user, long tokenId, String key, Client client, Long afterId) {
        return read(mcpActor(workspace, user, tokenId, key, client), afterId);
    }

    @Transactional
    public Line postMcp(long workspace, long user, long tokenId, String key, Client client, Post request) {
        return post(mcpActor(workspace, user, tokenId, key, client), request);
    }

    @Transactional
    public Page read(String key, String authorization, Long afterId) {
        return read(authenticate(key, authorization), afterId);
    }

    private Page read(Actor actor, Long afterId) {
        var row = actor.row();
        if (afterId != null && afterId < 0) throw invalid();
        // Join at the latest page. Subsequent reads advance in order without skipping a burst.
        var batch = afterId == null ? dao.listMessages(row.id(), null, PAGE_SIZE).reversed()
                : dao.listMessagesAfter(row.id(), afterId, PAGE_SIZE + 1);
        var page = batch.stream().limit(PAGE_SIZE).toList();
        long next = page.isEmpty() ? Objects.requireNonNullElse(afterId, 0L) : page.getLast().id();
        var lines = page.stream().filter(m -> m.revokedAt() == null && m.content() != null
                && !"SYSTEM".equals(m.senderType())).map(LocalDiscussionAgentService::line).toList();
        return new Page(row.workitemId(), lines, next, batch.size() > PAGE_SIZE);
    }

    @Transactional
    public Line post(String key, String authorization, Post request) {
        return post(authenticate(key, authorization), request);
    }

    private Line post(Actor actor, Post request) {
        var row = actor.row();
        if (request == null || request.content() == null || request.content().isBlank()
                || request.content().length() > 16000 || request.content().matches("(?s).*(?:awchat_(QODER|CODEX)_[0-9]+_[a-f0-9]{64}|awmcp_[A-Za-z0-9_-]{43}).*")
                || request.clientMsgId() == null || !request.clientMsgId().matches("[a-zA-Z0-9_-]{1,64}")) throw invalid();
        String sender = "LOCAL_" + actor.client();
        String id = DiscussionService.sha256(actor.grantDigest() + ":" + request.clientMsgId());
        var existing = dao.findMessageByClientId(row.id(), id);
        if (existing != null) {
            if (existing.revokedAt() != null || !sender.equals(existing.senderType()) || existing.senderId() != actor.owner()
                    || !Objects.equals(existing.content(), request.content())
                    || !Objects.equals(existing.replyToId(), request.replyToId())) throw new BizException(ErrorCode.CONFLICT);
            return line(existing);
        }
        if (request.replyToId() != null) {
            var parent = dao.findMessageInDiscussion(row.id(), request.replyToId());
            if (parent == null || parent.revokedAt() != null) throw invalid();
        }
        if (redis.exIncrBy(actor.slot() + ":posts", 1, 60) > 30) throw new BizException(ErrorCode.RATE_LIMITED);
        if (dao.insertMessageIfOpen(row.tenantId(), row.id(), sender, actor.owner(), "TEXT", request.content(),
                request.replyToId(), null, id, row.lifecycleVersion()) != 1) throw unauthorized();
        return line(dao.findMessageByClientId(row.id(), id));
    }

    private static Line line(MessageRow m) {
        return new Line(m.id(), m.senderType(), m.senderId(), m.content(), m.replyToId(), m.createdAt().getTime());
    }

    private static BizException unauthorized() {
        return BizException.keyed(ErrorCode.UNAUTHORIZED, "discussion.error.local_agent_expired", null, "invalid discussion grant");
    }

    private static BizException invalid() {
        return BizException.keyed(ErrorCode.PARAM_INVALID, "discussion.error.local_agent_message", null, "invalid local agent message");
    }
}
