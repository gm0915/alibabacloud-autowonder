package com.aliyun.autowonder.approval;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Statement;
import java.sql.Timestamp;
import java.util.*;

@Repository
public class DiscussionDao {

    public record DiscussionRow(long id, long tenantId, long workitemId, String discussionKey, String lifecycle,
            long lifecycleVersion, String closedReason, Timestamp closedAt, long createdBy, Timestamp createdAt) {}

    public record ParticipantRow(long userId, String role) {}

    public record MessageRow(long id, long discussionId, String senderType, long senderId, String kind,
            String content, Long replyToId, String attachmentRefs, String clientMsgId,
            Timestamp createdAt, Timestamp revokedAt, long lifecycleVersion, String mentions, String chiefAction,
            String chiefRequestId, String sourceContentHash) {
        public MessageRow(long id, long discussionId, String senderType, long senderId, String kind,
                String content, Long replyToId, String attachmentRefs, String clientMsgId,
                Timestamp createdAt, Timestamp revokedAt) {
            this(id, discussionId, senderType, senderId, kind, content, replyToId, attachmentRefs, clientMsgId,
                    createdAt, revokedAt, 0L, null, null, null, null);
        }
    }

    public record WorkitemState(long workitemId, String title, String contentMd, String statusCategory,
            String statusCode, String statusName, Long sdlcId, Long assigneeRef, Long assignOperatorId) {}

    public record DiscussionSummary(DiscussionRow discussion, String workitemTitle, String statusCategory,
            String lastMessage, Long lastSenderId, Timestamp lastMessageAt, long unreadCount, String lastSenderType) {
        public DiscussionSummary(DiscussionRow discussion, String workitemTitle, String statusCategory,
                String lastMessage, Long lastSenderId, Timestamp lastMessageAt, long unreadCount) {
            this(discussion, workitemTitle, statusCategory, lastMessage, lastSenderId, lastMessageAt, unreadCount, null);
        }
    }

    public record CrossDiscussionHit(String discussionKey, long workitemId, String workitemTitle, long messageId,
            long senderId, String senderType, String content, String attachmentRefs, Timestamp createdAt,
            long workspaceId) {
        public CrossDiscussionHit(String discussionKey, long workitemId, String workitemTitle, long messageId,
                long senderId, String senderType, String content, String attachmentRefs, Timestamp createdAt) {
            this(discussionKey, workitemId, workitemTitle, messageId, senderId, senderType, content,
                    attachmentRefs, createdAt, 0L);
        }
    }

    private static final RowMapper<DiscussionRow> DISCUSSION = (rs, i) -> new DiscussionRow(
            rs.getLong("id"), rs.getLong("tenant_id"), rs.getLong("workitem_id"), rs.getString("discussion_key"),
            rs.getString("lifecycle"), rs.getLong("lifecycle_version"), rs.getString("closed_reason"),
            rs.getTimestamp("closed_at"), rs.getLong("created_by"), rs.getTimestamp("gmt_create"));

    private static final RowMapper<MessageRow> MESSAGE = (rs, i) -> new MessageRow(
            rs.getLong("id"), rs.getLong("discussion_id"), rs.getString("sender_type"), rs.getLong("sender_id"),
            rs.getString("kind"), rs.getString("content"), nullableLong(rs.getObject("reply_to_id")),
            rs.getString("attachment_refs"), rs.getString("client_msg_id"),
            rs.getTimestamp("gmt_create"), rs.getTimestamp("revoked_at"), rs.getLong("lifecycle_version"),
            rs.getString("mentions"), rs.getString("chief_action"), rs.getString("chief_request_id"),
            rs.getString("source_content_hash"));

    private final JdbcTemplate jdbc;

    public DiscussionDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public DiscussionRow findByWorkitem(long tenantId, long workitemId) {
        return jdbc.query("SELECT * FROM workitem_discussion WHERE tenant_id=? AND workitem_id=?",
                DISCUSSION, tenantId, workitemId).stream().findFirst().orElse(null);
    }

    public DiscussionRow findByKey(long tenantId, String discussionKey) {
        return jdbc.query("SELECT * FROM workitem_discussion WHERE tenant_id=? AND discussion_key=?",
                DISCUSSION, tenantId, discussionKey).stream().findFirst().orElse(null);
    }

    public DiscussionRow findById(long discussionId) {
        return jdbc.query("SELECT * FROM workitem_discussion WHERE id=?", DISCUSSION, discussionId)
                .stream().findFirst().orElse(null);
    }

    public DiscussionRow lockByWorkitem(long tenantId, long workitemId) {
        return jdbc.query("SELECT * FROM workitem_discussion WHERE tenant_id=? AND workitem_id=? FOR UPDATE",
                DISCUSSION, tenantId, workitemId).stream().findFirst().orElse(null);
    }

    public DiscussionRow lockById(long discussionId) {
        return jdbc.query("SELECT * FROM workitem_discussion WHERE id=? FOR UPDATE", DISCUSSION, discussionId)
                .stream().findFirst().orElse(null);
    }

    public long insertDiscussion(long tenantId, long workitemId, String discussionKey, long createdBy) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(
                    "INSERT INTO workitem_discussion (tenant_id,workitem_id,discussion_key,created_by) VALUES (?,?,?,?)",
                    new String[]{"id"});
            ps.setLong(1, tenantId);
            ps.setLong(2, workitemId);
            ps.setString(3, discussionKey);
            ps.setLong(4, createdBy);
            return ps;
        }, keys);
        Number key = keys.getKey();
        return key == null ? 0L : key.longValue();
    }

    public void addParticipant(long discussionId, long userId, String role) {
        jdbc.update("INSERT IGNORE INTO workitem_discussion_participant (discussion_id,user_id,role) VALUES (?,?,?)",
                discussionId, userId, role);
        if ("APPROVER".equals(role)) {
            jdbc.update("UPDATE workitem_discussion_participant SET role='APPROVER' WHERE discussion_id=? AND user_id=? AND role<>'CREATOR'",
                    discussionId, userId);
        }
    }

    public boolean isParticipant(long discussionId, long userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM workitem_discussion_participant WHERE discussion_id=? AND user_id=?",
                Integer.class, discussionId, userId);
        return count != null && count > 0;
    }

    public boolean isParticipantForUpdate(long discussionId, long userId) {
        return !jdbc.query("SELECT user_id FROM workitem_discussion_participant WHERE discussion_id=? AND user_id=? FOR UPDATE",
                (rs, i) -> rs.getLong("user_id"), discussionId, userId).isEmpty();
    }

    public String participantRole(long discussionId, long userId) {
        return jdbc.query("SELECT role FROM workitem_discussion_participant WHERE discussion_id=? AND user_id=?",
                rs -> rs.next() ? rs.getString(1) : null, discussionId, userId);
    }

    public int removeParticipant(long discussionId, long userId) {
        return jdbc.update("DELETE FROM workitem_discussion_participant WHERE discussion_id=? AND user_id=?",
                discussionId, userId);
    }

    public record ChatAgent(long id, String name, long versionId) {}

    // Only the published version matters. Draft edits neither grant nor remove chat eligibility.
    private static final String CHAT_AGENTS = """
            SELECT a.id, a.name, v.id AS version_id
            FROM agent a JOIN agent_version v ON v.tenant_id=a.tenant_id AND v.agent_id=a.id AND v.id=a.online_version_id
            WHERE a.tenant_id=? AND a.kind='STANDARD' AND a.status='ONLINE' AND a.is_deleted=0
              AND v.status='APPROVED' AND v.is_deleted=0
            """;
    private static final RowMapper<ChatAgent> CHAT_AGENT = (rs, i) ->
            new ChatAgent(rs.getLong("id"), rs.getString("name"), rs.getLong("version_id"));

    public List<ChatAgent> chatAgents(long tenantId) {
        return jdbc.query(CHAT_AGENTS + " ORDER BY a.name, a.id", CHAT_AGENT, tenantId);
    }

    public ChatAgent chatAgent(long tenantId, long id, boolean lock) {
        return jdbc.query(CHAT_AGENTS + " AND a.id=?" + (lock ? " FOR UPDATE" : ""), CHAT_AGENT, tenantId, id)
                .stream().findFirst().orElse(null);
    }

    /** Resolve only current members of this discussion and workspace, never arbitrary account IDs. */
    public String mentionName(long tenantId, long discussionId, long userId) {
        return jdbc.query("""
                SELECT COALESCE(NULLIF(u.nickname,''),u.username) AS display_name
                FROM workitem_discussion_participant p
                JOIN org_member m ON m.user_id=p.user_id AND m.tenant_id=? AND m.status=0 AND m.is_deleted=0
                JOIN `user` u ON u.id=m.user_id AND u.status=0 AND u.is_deleted=0
                WHERE p.discussion_id=? AND p.user_id=? FOR UPDATE
                """, (rs, i) -> rs.getString("display_name"), tenantId, discussionId, userId)
                .stream().findFirst().orElse(null);
    }

    public boolean isWorkspaceMember(long tenantId, long userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM org_member WHERE tenant_id=? AND user_id=? AND status=0 AND is_deleted=0",
                Integer.class, tenantId, userId);
        return count != null && count > 0;
    }

    // Removing and reinviting the same user must not resurrect a previous delegation.
    Long localAgentParticipant(long discussionId, long userId) {
        return jdbc.query("""
                SELECT p.id FROM workitem_discussion_participant p
                JOIN workitem_discussion d ON d.id=p.discussion_id
                JOIN workitem w ON w.tenant_id=d.tenant_id AND w.id=d.workitem_id AND w.is_deleted=0
                JOIN `user` u ON u.id=p.user_id AND u.status=0 AND u.is_deleted=0
                WHERE p.discussion_id=? AND p.user_id=? FOR UPDATE
                """, rs -> rs.next() ? rs.getLong(1) : null, discussionId, userId);
    }

    List<String> visibleAttachmentRefs(long discussionId, boolean lock) {
        return jdbc.queryForList("""
                SELECT attachment_refs FROM workitem_discussion_message
                WHERE discussion_id=? AND revoked_at IS NULL AND attachment_refs IS NOT NULL
                """ + (lock ? " FOR UPDATE" : ""), String.class, discussionId);
    }

    int attachReplyFile(long discussionId, long messageId, long fileId) {
        return jdbc.update("""
                UPDATE workitem_discussion_message SET attachment_refs=?
                WHERE discussion_id=? AND id=? AND revoked_at IS NULL AND attachment_refs IS NULL
                  AND kind IN ('CHIEF_REPLY','AGENT_REPLY')
                """, "[" + fileId + "]", discussionId, messageId);
    }

    public MessageRow findMessageInDiscussion(long discussionId, long messageId) {
        return jdbc.query("SELECT * FROM workitem_discussion_message WHERE discussion_id=? AND id=?",
                MESSAGE, discussionId, messageId).stream().findFirst().orElse(null);
    }

    /** Only include actual speech and server-generated boundaries, never revoked or previous-lifecycle text. */
    List<MessageRow> summaryPage(DiscussionRow discussion, long throughId, boolean humanOnly, int limit) {
        return jdbc.query("""
                SELECT * FROM workitem_discussion_message
                WHERE discussion_id=? AND lifecycle_version=? AND id<=? AND revoked_at IS NULL
                  AND content IS NOT NULL AND TRIM(content)<>''
                  AND (sender_type='HUMAN'
                       OR (sender_type='CHIEF' AND kind='CHIEF_SUMMARY' AND chief_request_id LIKE 'discussion-chief:%:comment:%')
                       OR (?=FALSE AND ((sender_type='AGENT' AND kind='AGENT_REPLY')
                                      OR sender_type IN ('LOCAL_CODEX','LOCAL_QODER')
                                      OR (sender_type='CHIEF' AND kind='CHIEF_REPLY'))))
                ORDER BY id DESC LIMIT ?
                """, MESSAGE, discussion.id(), discussion.lifecycleVersion(), throughId, humanOnly, limit);
    }

    public List<MessageRow> listMessagesByKind(long discussionId, String kind, int limit) {
        return jdbc.query("SELECT * FROM workitem_discussion_message WHERE discussion_id=? AND kind=? AND revoked_at IS NULL ORDER BY id DESC LIMIT ?",
                MESSAGE, discussionId, kind, limit);
    }

    public List<CrossDiscussionHit> searchAcrossDiscussions(long tenantId, long userId, String keyword,
            Long senderId, Timestamp from, Timestamp to, int limit) {
        return searchAcrossDiscussions(tenantId, userId, keyword, senderId, from, to, null, limit);
    }

    public List<CrossDiscussionHit> searchAcrossDiscussions(long tenantId, long userId, String keyword,
            Long senderId, Timestamp from, Timestamp to, Long cursor, int limit) {
        String pattern = "%" + escapeLike(keyword) + "%";
        StringBuilder sql = new StringBuilder("""
                SELECT d.discussion_key, d.workitem_id, w.title AS workitem_title, m.id AS message_id,
                       m.sender_id, m.sender_type, m.content, m.attachment_refs, m.gmt_create
                FROM workitem_discussion_message m
                JOIN workitem_discussion d ON d.id=m.discussion_id AND d.tenant_id=m.tenant_id
                JOIN workitem_discussion_participant p ON p.discussion_id=d.id AND p.user_id=?
                LEFT JOIN workitem w ON w.id=d.workitem_id AND w.tenant_id=d.tenant_id
                WHERE d.tenant_id=? AND m.revoked_at IS NULL
                  AND (m.content LIKE ? ESCAPE '!' OR m.attachment_refs LIKE ? ESCAPE '!')
                """);
        List<Object> args = new ArrayList<>(List.of(userId, tenantId, pattern, pattern));
        if (senderId != null) {
            sql.append(" AND m.sender_id=?");
            args.add(senderId);
        }
        if (from != null) {
            sql.append(" AND m.gmt_create>=?");
            args.add(from);
        }
        if (to != null) {
            sql.append(" AND m.gmt_create<=?");
            args.add(to);
        }
        if (cursor != null) {
            sql.append(" AND (m.gmt_create,m.id)<(SELECT c.gmt_create,c.id FROM workitem_discussion_message c WHERE c.id=? AND c.tenant_id=?)");
            args.add(cursor);
            args.add(tenantId);
        }
        sql.append(" ORDER BY m.gmt_create DESC,m.id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, i) -> new CrossDiscussionHit(rs.getString("discussion_key"),
                rs.getLong("workitem_id"), rs.getString("workitem_title"), rs.getLong("message_id"),
                rs.getLong("sender_id"), rs.getString("sender_type"), rs.getString("content"),
                rs.getString("attachment_refs"), rs.getTimestamp("gmt_create"), tenantId), args.toArray());
    }

    public List<ParticipantRow> listParticipants(long discussionId) {
        return jdbc.query("SELECT user_id,role FROM workitem_discussion_participant WHERE discussion_id=? ORDER BY id",
                (rs, i) -> new ParticipantRow(rs.getLong("user_id"), rs.getString("role")), discussionId);
    }

    public DiscussionRow updateLifecycle(long discussionId, String lifecycle, String reason) {
        jdbc.update("UPDATE workitem_discussion SET lifecycle=?,lifecycle_version=lifecycle_version+1,closed_reason=?,closed_at=CASE WHEN ?='READ_ONLY' THEN CURRENT_TIMESTAMP(3) ELSE NULL END WHERE id=?",
                lifecycle, reason, lifecycle, discussionId);
        return findById(discussionId);
    }

    public Long lastReadMessageId(long discussionId, long userId) {
        return jdbc.query("SELECT last_read_message_id FROM workitem_discussion_participant WHERE discussion_id=? AND user_id=?",
                rs -> rs.next() ? nullableLong(rs.getObject(1)) : null, discussionId, userId);
    }

    public boolean touchRead(long discussionId, long userId, long messageId) {
        return jdbc.update("UPDATE workitem_discussion_participant SET last_read_message_id=GREATEST(last_read_message_id,?) WHERE discussion_id=? AND user_id=?",
                messageId, discussionId, userId) > 0;
    }

    /**
     * Conditional append: the row is written only while the discussion is still OPEN at the
     * expected lifecycle version, so a concurrent close/reopen can never be crossed.
     */
    public int insertMessageIfOpen(long tenantId, long discussionId, String senderType, long senderId,
            String kind, String content, Long replyToId, String attachmentRefs, String clientMsgId,
            long lifecycleVersion) {
        return jdbc.update("""
                INSERT INTO workitem_discussion_message
                    (tenant_id,discussion_id,sender_type,sender_id,kind,content,reply_to_id,attachment_refs,client_msg_id,lifecycle_version)
                SELECT ?,?,?,?,?,?,?,?,?,? FROM workitem_discussion d
                WHERE d.id=? AND d.lifecycle='OPEN' AND d.lifecycle_version=?
                """, tenantId, discussionId, senderType, senderId, kind, content, replyToId, attachmentRefs,
                clientMsgId, lifecycleVersion, discussionId, lifecycleVersion);
    }

    public int insertBoundMessageIfOpen(long tenantId, long discussionId, String senderType, long senderId,
            String kind, String content, Long replyToId, String attachmentRefs, String clientMsgId,
            long lifecycleVersion, String mentions, String chiefAction, String chiefRequestId, String sourceContentHash) {
        return jdbc.update("""
                INSERT INTO workitem_discussion_message
                    (tenant_id,discussion_id,sender_type,sender_id,kind,content,reply_to_id,attachment_refs,client_msg_id,
                     lifecycle_version,mentions,chief_action,chief_request_id,source_content_hash)
                SELECT ?,?,?,?,?,?,?,?,?,?,?,?,?,? FROM workitem_discussion d
                WHERE d.id=? AND d.tenant_id=? AND d.lifecycle='OPEN' AND d.lifecycle_version=?
                """, tenantId, discussionId, senderType, senderId, kind, content, replyToId, attachmentRefs,
                clientMsgId, lifecycleVersion, mentions, chiefAction, chiefRequestId, sourceContentHash,
                discussionId, tenantId, lifecycleVersion);
    }

    public MessageRow findChiefResult(long discussionId, String chiefRequestId) {
        return jdbc.query("SELECT * FROM workitem_discussion_message WHERE discussion_id=? AND chief_request_id=? AND sender_type IN ('CHIEF','AGENT') AND revoked_at IS NULL",
                MESSAGE, discussionId, chiefRequestId).stream().findFirst().orElse(null);
    }

    public MessageRow insertMessage(long tenantId, long discussionId, String senderType, long senderId,
            String kind, String content, Long replyToId, String attachmentRefs, String clientMsgId,
            long lifecycleVersion) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(
                    "INSERT INTO workitem_discussion_message (tenant_id,discussion_id,sender_type,sender_id,kind,content,reply_to_id,attachment_refs,client_msg_id,lifecycle_version) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    new String[]{"id"});
            ps.setLong(1, tenantId);
            ps.setLong(2, discussionId);
            ps.setString(3, senderType);
            ps.setLong(4, senderId);
            ps.setString(5, kind);
            ps.setString(6, content);
            ps.setObject(7, replyToId);
            ps.setString(8, attachmentRefs);
            ps.setString(9, clientMsgId);
            ps.setLong(10, lifecycleVersion);
            return ps;
        }, keys);
        Number key = keys.getKey();
        return findMessage(key == null ? 0L : key.longValue());
    }

    public MessageRow findMessageByClientId(long discussionId, String clientMsgId) {
        return jdbc.query("SELECT * FROM workitem_discussion_message WHERE discussion_id=? AND client_msg_id=?",
                MESSAGE, discussionId, clientMsgId).stream().findFirst().orElse(null);
    }

    public MessageRow findMessage(long messageId) {
        return jdbc.query("SELECT * FROM workitem_discussion_message WHERE id=?", MESSAGE, messageId)
                .stream().findFirst().orElse(null);
    }

    public List<MessageRow> listMessages(long discussionId, Long beforeId, int limit) {
        if (beforeId == null) {
            return jdbc.query("SELECT * FROM workitem_discussion_message WHERE discussion_id=? ORDER BY id DESC LIMIT ?",
                    MESSAGE, discussionId, limit);
        }
        return jdbc.query("SELECT * FROM workitem_discussion_message WHERE discussion_id=? AND id<? ORDER BY id DESC LIMIT ?",
                MESSAGE, discussionId, beforeId, limit);
    }

    public List<MessageRow> listMessagesAfter(long discussionId, long afterId, int limit) {
        return jdbc.query("SELECT * FROM workitem_discussion_message WHERE discussion_id=? AND id>? ORDER BY id ASC LIMIT ?",
                MESSAGE, discussionId, afterId, limit);
    }

    public List<MessageRow> searchMessages(long discussionId, String keyword, Long senderId,
            Timestamp from, Timestamp to, int limit) {
        return searchMessages(discussionId, keyword, senderId, from, to, null, limit);
    }

    public List<MessageRow> searchMessages(long discussionId, String keyword, Long senderId,
            Timestamp from, Timestamp to, Long cursor, int limit) {
        String pattern = "%" + escapeLike(keyword) + "%";
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM workitem_discussion_message WHERE discussion_id=? AND revoked_at IS NULL AND (content LIKE ? ESCAPE '!' OR attachment_refs LIKE ? ESCAPE '!')");
        List<Object> args = new ArrayList<>(List.of(discussionId, pattern, pattern));
        if (senderId != null) {
            sql.append(" AND sender_id=?");
            args.add(senderId);
        }
        if (from != null) {
            sql.append(" AND gmt_create>=?");
            args.add(from);
        }
        if (to != null) {
            sql.append(" AND gmt_create<=?");
            args.add(to);
        }
        if (cursor != null) {
            sql.append(" AND (gmt_create,id)<(SELECT c.gmt_create,c.id FROM workitem_discussion_message c WHERE c.id=? AND c.discussion_id=?)");
            args.add(cursor);
            args.add(discussionId);
        }
        sql.append(" ORDER BY gmt_create DESC,id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), MESSAGE, args.toArray());
    }

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    public int revokeMessage(long discussionId, long messageId, long senderId) {
        return jdbc.update("UPDATE workitem_discussion_message SET revoked_at=CURRENT_TIMESTAMP(3) WHERE discussion_id=? AND id=? AND sender_id=? AND sender_type='HUMAN' AND revoked_at IS NULL",
                discussionId, messageId, senderId);
    }

    public List<DiscussionSummary> listMine(long tenantId, long userId, int limit) {
        return jdbc.query("""
                SELECT d.*, w.title AS workitem_title, sn.category AS status_category,
                       (SELECT m.content FROM workitem_discussion_message m WHERE m.discussion_id=d.id AND m.revoked_at IS NULL ORDER BY m.id DESC LIMIT 1) AS last_message,
                       (SELECT m.sender_id FROM workitem_discussion_message m WHERE m.discussion_id=d.id AND m.revoked_at IS NULL ORDER BY m.id DESC LIMIT 1) AS last_sender_id,
                       (SELECT m.sender_type FROM workitem_discussion_message m WHERE m.discussion_id=d.id AND m.revoked_at IS NULL ORDER BY m.id DESC LIMIT 1) AS last_sender_type,
                       (SELECT m.gmt_create FROM workitem_discussion_message m WHERE m.discussion_id=d.id AND m.revoked_at IS NULL ORDER BY m.id DESC LIMIT 1) AS last_message_at,
                       (SELECT COUNT(*) FROM workitem_discussion_message m WHERE m.discussion_id=d.id AND m.id>p.last_read_message_id AND m.sender_id<>? AND m.revoked_at IS NULL) AS unread_count
                FROM workitem_discussion d
                JOIN workitem_discussion_participant p ON p.discussion_id=d.id AND p.user_id=?
                LEFT JOIN workitem w ON w.id=d.workitem_id AND w.tenant_id=d.tenant_id
                LEFT JOIN status_node sn ON sn.id=w.status_node_id AND sn.tenant_id=w.tenant_id
                WHERE d.tenant_id=?
                ORDER BY COALESCE((SELECT m.gmt_create FROM workitem_discussion_message m WHERE m.discussion_id=d.id AND m.revoked_at IS NULL ORDER BY m.id DESC LIMIT 1), d.gmt_create) DESC, d.id DESC
                LIMIT ?
                """, (rs, i) -> new DiscussionSummary(
                new DiscussionRow(rs.getLong("id"), rs.getLong("tenant_id"), rs.getLong("workitem_id"),
                        rs.getString("discussion_key"), rs.getString("lifecycle"), rs.getLong("lifecycle_version"),
                        rs.getString("closed_reason"), rs.getTimestamp("closed_at"), rs.getLong("created_by"),
                        rs.getTimestamp("gmt_create")),
                rs.getString("workitem_title"), rs.getString("status_category"), rs.getString("last_message"),
                nullableLong(rs.getObject("last_sender_id")), rs.getTimestamp("last_message_at"), rs.getLong("unread_count"),
                rs.getString("last_sender_type")),
                userId, userId, tenantId, limit);
    }

    public WorkitemState workitemState(long tenantId, long workitemId) {
        return workitemState(tenantId, workitemId, false);
    }

    public WorkitemState workitemStateForUpdate(long tenantId, long workitemId) {
        return workitemState(tenantId, workitemId, true);
    }

    private WorkitemState workitemState(long tenantId, long workitemId, boolean forUpdate) {
        return jdbc.query("""
                SELECT w.id AS workitem_id, w.title, w.content_md, w.sdlc_id, w.assignee_ref, w.assign_operator_id,
                       sn.category AS status_category, sn.code AS status_code, sn.name AS status_name
                FROM workitem w
                LEFT JOIN status_node sn ON sn.id=w.status_node_id AND sn.tenant_id=w.tenant_id
                WHERE w.tenant_id=? AND w.id=? AND w.is_deleted=0
                """ + (forUpdate ? " FOR UPDATE" : ""), (rs, i) -> new WorkitemState(rs.getLong("workitem_id"), rs.getString("title"),
                rs.getString("content_md"), rs.getString("status_category"), rs.getString("status_code"),
                rs.getString("status_name"), nullableLong(rs.getObject("sdlc_id")), nullableLong(rs.getObject("assignee_ref")),
                nullableLong(rs.getObject("assign_operator_id"))), tenantId, workitemId).stream().findFirst().orElse(null);
    }

    private static Long nullableLong(Object value) {
        // MySQL returns BigInteger for UNSIGNED BIGINT; H2 commonly returns Long.
        return value == null ? null : ((Number) value).longValue();
    }

    public void lockWorkitem(long tenantId, long workitemId) {
        jdbc.query("SELECT id FROM workitem WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                rs -> { return rs.next(); }, tenantId, workitemId);
    }
}
