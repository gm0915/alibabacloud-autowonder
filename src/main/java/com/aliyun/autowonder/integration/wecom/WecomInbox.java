package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.conversation.AgentConversationService;
import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.ImRouteSnapshot;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Durable WeCom group inbox: deduplicate on receipt, then submit the turn outside the socket. */
@Service
public class WecomInbox {
    private static final Logger LOG = LoggerFactory.getLogger(WecomInbox.class);
    private static final String WECOM = "WECOM";
    private static final String ENABLED = "ENABLED";
    private static final String ROUTE_CHANGED = "路由已变更，消息未处理";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final WecomBindingDao bindings;
    private final AgentConversationService conversations;
    private final ImChannelAdmissionService admission;
    private final PlatformImChannelConfigService imConfigs;

    public WecomInbox(JdbcTemplate jdbc, ObjectMapper json, WecomBindingDao bindings,
                      AgentConversationService conversations,
                      ImChannelAdmissionService admission,
                      PlatformImChannelConfigService imConfigs) {
        this.jdbc = jdbc;
        this.json = json;
        this.bindings = bindings;
        this.conversations = conversations;
        this.admission = admission;
        this.imConfigs = imConfigs;
    }

    public boolean accept(PlatformImChannelConfigDO config, WecomProtocol.Inbound message,
                       String content) {
        if (config == null || message == null || content == null || content.isBlank()) {
            return false;
        }
        Instant eventTime = message.createdAt() > 0
                ? Instant.ofEpochMilli(message.createdAt()) : null;
        ImChannelAdmissionService.Result result = admission.admit(WECOM, eventTime,
                new ImChannelAdmissionService.ReceiptWriter() {
                    @Override
                    public boolean alreadyReceived(ImChannelAdmissionService.Context context) {
                        return exists(config.getId(), message.chatId(), message.msgId());
                    }

                    @Override
                    public ImRouteSnapshot persist(ImChannelAdmissionService.Context context) {
                        var current = context.groupChatConfig();
                        if (!context.groupChatEnabled() || !Objects.equals(current.getId(), config.getId())
                                || routeVersion(current) != routeVersion(config)) {
                            return null;
                        }
                        WecomBinding binding = bindings.findSharedByConfigAndGroup(
                                config.getId(), message.chatId());
                        if (binding == null || !ENABLED.equals(binding.getStatus())) {
                            return null;
                        }
                        ImRouteSnapshot snapshot = ImRouteSnapshot.shared(WECOM, binding.getId(),
                                config.getId(), routeVersion(binding), routeVersion(config),
                                binding.getTenantId(), binding.getAgentId(), message.chatId(),
                                context.generation(), System.currentTimeMillis());
                        try {
                            insert(binding.getId(), binding.getTenantId(), binding.getAgentId(),
                                    message, content, snapshot);
                        } catch (DuplicateKeyException duplicate) {
                            return null;
                        }
                        return snapshot;
                    }
                });
        if (!result.accepted()) {
            LOG.info("WeCom inbound not admitted reason={} configId={}", result.reason(),
                    config.getId());
        }
        return result.accepted() || result.decision() == ImChannelAdmissionService.Decision.DUPLICATE;
    }

    private boolean exists(Long platformConfigId, String groupId, String messageId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wecom_message_inbox WHERE platform_config_id=? AND group_id=? AND message_id=?",
                Integer.class, platformConfigId, groupId, messageId);
        return count != null && count > 0;
    }

    private void insert(long bindingId, long tenantId, long agentId,
                        WecomProtocol.Inbound message, String content, ImRouteSnapshot snapshot) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("content", content);
        payload.put("userId", message.userId());
        try {
            jdbc.update(
                    "INSERT INTO wecom_message_inbox (binding_id,tenant_id,agent_id,platform_config_id,group_id,message_id,payload,receipt_context) VALUES (?,?,?,?,?,?,?,?)",
                    bindingId, tenantId, agentId, snapshot.platformConfigId(), message.chatId(),
                    message.msgId(), json.writeValueAsString(payload), snapshot.toJson(json));
        } catch (DuplicateKeyException duplicate) {
            throw duplicate;
        } catch (Exception e) {
            throw new IllegalStateException("无法写入企业微信收件箱", e);
        }
    }

    @Scheduled(fixedDelayString = "${wecom.inbox.poll-ms:3000}",
            initialDelayString = "${wecom.inbox.initial-delay-ms:15000}")
    public void drain() {
        var rows = jdbc.query(
                "SELECT * FROM wecom_message_inbox WHERE status IN ('PENDING','PROCESSING') AND available_at<=CURRENT_TIMESTAMP ORDER BY id LIMIT 20",
                (rs, n) -> new Item(rs.getLong("id"), rs.getLong("binding_id"),
                        rs.getLong("tenant_id"), rs.getLong("agent_id"),
                        rs.getLong("platform_config_id"), rs.getString("group_id"),
                        rs.getString("message_id"), rs.getString("payload"),
                        rs.getString("receipt_context"), rs.getInt("attempts")));
        for (Item row : rows) {
            int claimed = jdbc.update(
                    "UPDATE wecom_message_inbox SET status='PROCESSING',attempts=attempts+1,available_at=? WHERE id=? AND attempts=? AND status IN ('PENDING','PROCESSING') AND available_at<=CURRENT_TIMESTAMP",
                    new Timestamp(System.currentTimeMillis() + 120_000), row.id(), row.attempts());
            if (claimed == 0) {
                continue;
            }
            WecomBinding binding = bindings.find(row.tenantId(), row.bindingId());
            try {
                ImRouteSnapshot snapshot = ImRouteSnapshot.parse(json, row.receiptContext());
                String invalid = targetInvalid(binding, row, snapshot);
                if (invalid != null) {
                    LOG.info("WeCom inbox discarded inboxId={} reason={}", row.id(), invalid);
                    finish(row, "DONE", ROUTE_CHANGED);
                    continue;
                }
                dispatch(binding, row, snapshot);
                finish(row, "DONE", null);
            } catch (Exception failure) {
                LOG.warn("WeCom inbox delivery failed inboxId={} attempt={} errorType={}", row.id(),
                        row.attempts() + 1, failure.getClass().getSimpleName());
                finish(row, row.attempts() >= 4 ? "FAILED" : "PENDING", "群消息处理失败");
            }
        }
    }

    private String targetInvalid(WecomBinding binding, Item row, ImRouteSnapshot snapshot) {
        if (binding == null || snapshot == null || !snapshot.valid()
                || !Objects.equals(binding.getId(), row.bindingId())
                || !Objects.equals(binding.getTenantId(), row.tenantId())
                || !Objects.equals(binding.getAgentId(), row.agentId())
                || !Objects.equals(binding.getPlatformConfigId(), row.platformConfigId())
                || !Objects.equals(binding.getGroupId(), row.groupId())
                || !ENABLED.equals(binding.getStatus())
                || routeVersion(binding) != snapshot.bindingRouteVersion()) {
            return "binding_route_changed";
        }
        PlatformImChannelConfigDO config = imConfigs.findNotify(WECOM);
        if (config == null || !WECOM.equals(config.getProvider())
                || !Integer.valueOf(1).equals(config.getEnabled())
                || routeVersion(config) != snapshot.configRouteVersion()) {
            return "config_route_changed";
        }
        return null;
    }

    private void dispatch(WecomBinding binding, Item row, ImRouteSnapshot snapshot)
            throws Exception {
        JsonNode payload = json.readTree(row.payload());
        String content = payload.path("content").asText();
        String userId = payload.path("userId").asText(null);
        WecomSourceContext source = new WecomSourceContext(binding.getId(), row.platformConfigId(),
                row.groupId(), row.messageId(), userId, snapshot);
        conversations.submitTurn(binding.getTenantId(), binding.getAgentId(), WECOM,
                row.groupId(), content, row.messageId(), json.writeValueAsString(source));
        bindings.health(binding, null);
    }

    private void finish(Item row, String status, String error) {
        jdbc.update(
                "UPDATE wecom_message_inbox SET status=?,last_error=?,available_at=? WHERE id=? AND attempts=? AND status='PROCESSING'",
                status, error, new Timestamp(System.currentTimeMillis()
                        + 30_000L * (row.attempts() + 1)), row.id(), row.attempts() + 1);
    }

    private static long routeVersion(WecomBinding binding) {
        return binding.getRouteVersion() == null ? 0 : binding.getRouteVersion();
    }

    private static long routeVersion(PlatformImChannelConfigDO config) {
        return config.getRouteVersion() == null ? 0 : config.getRouteVersion();
    }

    private record Item(long id, long bindingId, long tenantId, long agentId,
                        long platformConfigId, String groupId, String messageId, String payload,
                        String receiptContext, int attempts) {
    }
}
