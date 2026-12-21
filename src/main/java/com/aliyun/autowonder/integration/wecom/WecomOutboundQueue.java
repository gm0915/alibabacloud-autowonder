package com.aliyun.autowonder.integration.wecom;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;

/**
 * Persistent per-config outbound queue. Any node may enqueue; only the node that owns the WeCom
 * connection claims and sends, so a non-owner never reports a spurious delivery failure.
 */
@Repository
public class WecomOutboundQueue {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SENDING = "SENDING";
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    private static final RowMapper<WecomOutboundMessage> MAPPER = (rs, rowNum) -> new WecomOutboundMessage(
            rs.getLong("id"), rs.getLong("platform_config_id"), rs.getString("logical_key"),
            rs.getString("chat_id"), rs.getInt("chat_type"), rs.getString("content"),
            rs.getLong("route_version"), rs.getString("status"), rs.getInt("attempts"),
            rs.getString("request_id"), rs.getString("error_code"));

    private final JdbcTemplate jdbc;

    public WecomOutboundQueue(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts once per logical key; an existing row (an earlier attempt) wins.
     *
     * <p>Committed in its own transaction on purpose: the frame may be enqueued from inside the
     * delivery fence, and the owner on another node can only claim the row after this insert is
     * visible.</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void enqueue(Long platformConfigId, String logicalKey, String chatId, int chatType,
                        String content, long routeVersion) {
        try {
            jdbc.update(
                    "INSERT INTO wecom_outbound_message (platform_config_id,logical_key,chat_id,chat_type,content,route_version) VALUES (?,?,?,?,?,?)",
                    platformConfigId, logicalKey, chatId, chatType, content, routeVersion);
        } catch (DuplicateKeyException duplicate) {
            // The same logical message is already queued; the caller waits on that row.
        }
    }

    public WecomOutboundMessage findByKey(Long platformConfigId, String logicalKey) {
        return jdbc.query(
                "SELECT * FROM wecom_outbound_message WHERE platform_config_id=? AND logical_key=?",
                MAPPER, platformConfigId, logicalKey).stream().findFirst().orElse(null);
    }

    public List<WecomOutboundMessage> due(Long platformConfigId, int limit) {
        return jdbc.query(
                "SELECT * FROM wecom_outbound_message WHERE platform_config_id=? AND status IN ('PENDING','SENDING') AND available_at<=CURRENT_TIMESTAMP ORDER BY id LIMIT ?",
                MAPPER, platformConfigId, limit);
    }

    /** Exclusive claim mirroring the inbound inbox: attempts doubles as the optimistic version. */
    public int claim(Long id, int expectedAttempts, long leaseUntilMillis) {
        return jdbc.update(
                "UPDATE wecom_outbound_message SET status='SENDING',attempts=attempts+1,available_at=? WHERE id=? AND attempts=? AND status IN ('PENDING','SENDING') AND available_at<=CURRENT_TIMESTAMP",
                new Timestamp(leaseUntilMillis), id, expectedAttempts);
    }

    public int finish(Long id, int attempts, String status, String requestId, String errorCode) {
        return jdbc.update(
                "UPDATE wecom_outbound_message SET status=?,request_id=?,error_code=?,available_at=CURRENT_TIMESTAMP WHERE id=? AND status='SENDING' AND attempts=?",
                status, requestId, errorCode, id, attempts);
    }

    public int requeue(Long id, int attempts, long availableAtMillis, String errorCode) {
        return jdbc.update(
                "UPDATE wecom_outbound_message SET status='PENDING',error_code=?,available_at=? WHERE id=? AND status='SENDING' AND attempts=?",
                errorCode, new Timestamp(availableAtMillis), id, attempts);
    }

    /** Invalidates queued frames of a replaced bot identity: they must never reach the new bot. */
    public int invalidateRoute(Long platformConfigId, long routeVersion, String errorCode) {
        return jdbc.update(
                "UPDATE wecom_outbound_message SET status='FAILED',error_code=? WHERE platform_config_id=? AND route_version<>? AND status IN ('PENDING','SENDING')",
                errorCode, platformConfigId, routeVersion);
    }

    /**
     * Drops frames queued longer than the delivery window so a channel that was switched away and
     * back never backfills history.
     */
    public int invalidateStale(Long platformConfigId, long createdBeforeMillis, String errorCode) {
        return jdbc.update(
                "UPDATE wecom_outbound_message SET status='FAILED',error_code=? WHERE platform_config_id=? AND gmt_create<? AND status IN ('PENDING','SENDING')",
                errorCode, platformConfigId, new Timestamp(createdBeforeMillis));
    }

    /**
     * Withdraws a row only while it is claimed and in flight (status SENDING): its frame may have
     * left the socket, so it must never be sent again. A row requeued after a retryable or
     * rate-limited failure is PENDING and definitely unsent, so it is left for the owner to
     * deliver after a failover.
     *
     * <p>Committed in its own transaction for the same visibility reason as {@link #enqueue}.</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int markUnknownIfAttempted(Long platformConfigId, String logicalKey, String errorCode) {
        return jdbc.update(
                "UPDATE wecom_outbound_message SET status='UNKNOWN',error_code=? WHERE platform_config_id=? AND logical_key=? AND status='SENDING'",
                errorCode, platformConfigId, logicalKey);
    }
}