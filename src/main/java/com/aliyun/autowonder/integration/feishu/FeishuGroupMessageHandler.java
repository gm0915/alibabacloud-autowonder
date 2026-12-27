package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.im.GroupInfoCommand;
import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * Shared Feishu shared-group message handling used by both the HTTP callback and the persistent
 * connection entry. Callers authenticate the application identity and the current config first;
 * this class only dispatches commands and writes admitted messages into the inbox.
 */
public final class FeishuGroupMessageHandler {
    private static final Logger LOG = LoggerFactory.getLogger(FeishuGroupMessageHandler.class);
    private static final String FEISHU = "FEISHU";

    private final FeishuBindingService bindings;
    private final FeishuInbox inbox;
    private final ObjectMapper json;
    private final FeishuApiClient api;
    private final ImChannelAdmissionService admission;

    public FeishuGroupMessageHandler(FeishuBindingService bindings, FeishuInbox inbox,
                                     ObjectMapper json, FeishuApiClient api,
                                     ImChannelAdmissionService admission) {
        this.bindings = bindings;
        this.inbox = inbox;
        this.json = json;
        this.api = api;
        this.admission = admission;
    }

    /** Handles one group-chat event payload; messages for other chats are ignored by the inbox. */
    public void handle(PlatformImChannelConfigDO config, JsonNode payload) {
        String text = commandText(payload);
        if (text != null && isCommand(text)) {
            handleCommand(config, payload, text);
            return;
        }
        inbox.acceptShared(config, payload);
    }

    private boolean isCommand(String text) {
        return GroupInfoCommand.isGroupInfoCommand(text)
                || GroupInfoCommand.isLegacyBindingCommand(text);
    }

    private void handleCommand(PlatformImChannelConfigDO config, JsonNode payload, String text) {
        if (admission == null || !admission.allowsManagement(FEISHU) || api == null) {
            LOG.info("Feishu group command ignored: provider not selected configId={}", config.getId());
            return;
        }
        JsonNode msg = payload.path("message");
        String messageId = msg.path("message_id").asText();
        String chatId = msg.path("chat_id").asText();
        try {
            if (!mentioned(msg, api.botOpenIdForConfig(config))) {
                LOG.info("Feishu group command ignored: bot not mentioned configId={}", config.getId());
                return;
            }
            String reply;
            if (GroupInfoCommand.isGroupInfoCommand(text)) {
                FeishuBinding binding = bindings.findShared(config.getId(), chatId);
                String bound = binding == null
                        ? SystemMessages.render("im.group_info_unbound", null, "未绑定", Locale.CHINA)
                        : SystemMessages.render("im.group_info_bound", null, "已绑定", Locale.CHINA);
                boolean enabled = binding != null && "ENABLED".equals(binding.getStatus());
                String enabledText = SystemMessages.render(enabled
                        ? "im.group_info_enabled" : "im.group_info_disabled", null,
                        enabled ? "已启用" : "已停用", Locale.CHINA);
                reply = SystemMessages.render("im.group_info_reply",
                        new Object[]{chatId, bound, enabledText},
                        "群信息\n群 ID：" + chatId + "\n绑定状态：" + bound + "\n启用状态：" + enabledText,
                        Locale.CHINA);
            } else {
                // Historical binding command: group confirmation no longer exists.
                reply = SystemMessages.render("im.group_confirmation_removed", null,
                        "群确认已取消，请在空间消息渠道集成中管理群绑定", Locale.CHINA);
                LOG.info("Feishu group binding command rejected configId={}", config.getId());
            }
            api.replyForConfig(config, messageId, reply, messageId);
        } catch (RuntimeException e) {
            LOG.warn("Feishu group command failed configId={} errorType={}", config.getId(),
                    e.getClass().getSimpleName());
        }
    }

    private String textOf(JsonNode payload) {
        JsonNode msg = payload.path("message");
        if (!"text".equals(msg.path("message_type").asText())
                || !"user".equals(payload.path("sender").path("sender_type").asText())) {
            return null;
        }
        try {
            return json.readTree(msg.path("content").asText()).path("text").asText();
        } catch (Exception e) {
            return null;
        }
    }

    /** Feishu keeps mention keys in the text; strip them before matching a group command. */
    private String commandText(JsonNode payload) {
        String text = textOf(payload);
        if (text == null) {
            return null;
        }
        for (JsonNode mention : payload.path("message").path("mentions")) {
            String key = mention.path("key").asText();
            if (!key.isBlank()) {
                text = text.replace(key, "");
            }
        }
        String value = text.trim();
        if (value.startsWith("@")) {
            int separator = value.indexOf(' ');
            if (separator > 0) {
                value = value.substring(separator + 1).trim();
            }
        }
        return value.isBlank() ? null : value;
    }

    private boolean mentioned(JsonNode msg, String botId) {
        if (botId == null || botId.isBlank()) {
            return false;
        }
        for (JsonNode mention : msg.path("mentions")) {
            if (botId.equals(mention.path("id").path("open_id").asText())) {
                return true;
            }
        }
        return false;
    }
}