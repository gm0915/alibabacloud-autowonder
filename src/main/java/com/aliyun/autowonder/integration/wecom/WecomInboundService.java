package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.im.GroupInfoCommand;
import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.util.Locale;

/**
 * Dispatches inbound WeCom frames: group management commands run before business messages,
 * personal chats only expose the sender's own userid, and unbound groups never start an agent.
 * The command literals are protocol values and are never translated.
 */
@Service
public class WecomInboundService {
    private static final Logger LOG = LoggerFactory.getLogger(WecomInboundService.class);
    public static final String MY_ID_COMMAND = "我的ID";
    private static final String WECOM = "WECOM";

    private final WecomBindingService bindings;
    private final WecomInbox inbox;
    private final ImChannelAdmissionService admission;
    private final WecomOutboundSender outbound;
    private final WecomInboundRouter router;
    private WecomInboundDeduplicator deduplicator;

    public WecomInboundService(WecomBindingService bindings, WecomInbox inbox,
                               ImChannelAdmissionService admission,
                               WecomOutboundSender outbound, WecomInboundRouter router) {
        this.bindings = bindings;
        this.inbox = inbox;
        this.admission = admission;
        this.outbound = outbound;
        this.router = router;
    }

    @Autowired(required = false)
    void setDeduplicator(WecomInboundDeduplicator value) {
        this.deduplicator = value;
    }

    @PostConstruct
    void registerWithRouter() {
        router.register(this);
    }

    public void handle(PlatformImChannelConfigDO config, WecomProtocol.Inbound message) {
        try {
            Action action = decide(config, message);
            if (action != null) {
                if (action.reply() != null) {
                    send(config, message, action.reply());
                } else {
                    inbox.accept(config, message, action.command());
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("WeCom inbound handling failed configId={} errorType={}", config.getId(),
                    e.getClass().getSimpleName());
        }
    }

    /** Both transports use the same command and binding rules. Only the reply path differs. */
    record Action(String reply, String command, WecomBinding binding) {
        static Action immediate(String text) {
            return new Action(text, null, null);
        }
    }

    Action decide(PlatformImChannelConfigDO config, WecomProtocol.Inbound message) {
        if (config == null || message == null || message.text() == null) {
            return null;
        }
        if (message.group()) {
            return handleGroup(config, message);
        }
        return message.single() ? handleSingle(config, message) : null;
    }

    /**
     * Command replies never enter the durable inbox, so a repeated callback would answer twice.
     * Business messages keep relying on the inbox dedupe so a failed insert can still be retried.
     */
    private boolean commandAlreadySeen(PlatformImChannelConfigDO config,
                                       WecomProtocol.Inbound message) {
        // HTTP retries need the same passive response. Only socket pushes need this dedupe.
        if (deduplicator == null || !PlatformImChannelConfigService.isLongConnection(config)) {
            return false;
        }
        if (deduplicator.firstSeen(config.getId(), message.msgId())) {
            return false;
        }
        LOG.info("WeCom command callback duplicate ignored configId={} msgId={}", config.getId(),
                message.msgId());
        return true;
    }

    private Action handleGroup(PlatformImChannelConfigDO config, WecomProtocol.Inbound message) {
        if (!message.mentioned()) {
            // Group business messages only trigger when the bot is actually mentioned.
            return null;
        }
        String command = WecomProtocol.stripMention(message.text());
        if (command == null) {
            return null;
        }
        if (GroupInfoCommand.isGroupInfoCommand(command)) {
            if (commandAlreadySeen(config, message)) {
                return null;
            }
            return replyGroupInfo(config, message);
        }
        if (GroupInfoCommand.isLegacyBindingCommand(command)) {
            if (commandAlreadySeen(config, message)) {
                return null;
            }
            return reply("im.group_confirmation_removed",
                    "群确认已取消，请在空间消息渠道集成中管理群绑定。");
        }
        if (MY_ID_COMMAND.equals(command.trim())) {
            if (commandAlreadySeen(config, message)) {
                return null;
            }
            return reply("im.wecom_group_my_id_hint",
                    "请在私聊中向机器人发送「我的ID」获取你的企业微信用户 ID。");
        }
        WecomBinding binding = bindings.findShared(config.getId(), message.chatId());
        if (binding == null) {
            return reply("im.wecom_group_unbound",
                    "该群尚未绑定数字员工，请先在空间的消息渠道集成中绑定群 ID。");
        }
        if (!"ENABLED".equals(binding.getStatus())) {
            return reply("im.wecom_group_disabled",
                    "该群的数字员工绑定已停用，请联系空间管理员。");
        }
        return new Action(null, command, binding);
    }

    private Action handleSingle(PlatformImChannelConfigDO config, WecomProtocol.Inbound message) {
        if (!MY_ID_COMMAND.equals(message.text().trim())) {
            LOG.info("WeCom private message ignored reason=unsupported_command");
            return null;
        }
        if (commandAlreadySeen(config, message)) {
            return null;
        }
        if (message.userId() == null) {
            return reply("im.wecom_my_id_unavailable",
                    "无法获取你的企业微信用户 ID，请稍后重试。");
        }
        LOG.info("WeCom private ID command accepted");
        String text = SystemMessages.render("im.wecom_my_id_reply",
                new Object[]{message.userId()},
                "你的企业微信用户 ID（userid）：" + message.userId(), Locale.CHINA);
        return Action.immediate(text);
    }

    private Action replyGroupInfo(PlatformImChannelConfigDO config, WecomProtocol.Inbound message) {
        if (admission != null && !admission.allowsManagement(WECOM)) {
            LOG.info("WeCom group command ignored: provider not selected configId={}", config.getId());
            return null;
        }
        WecomBinding binding = bindings.findShared(config.getId(), message.chatId());
        String bound = SystemMessages.render(binding == null ? "im.group_info_unbound"
                : "im.group_info_bound", null, binding == null ? "未绑定" : "已绑定", Locale.CHINA);
        boolean enabled = binding != null && "ENABLED".equals(binding.getStatus());
        String enabledText = SystemMessages.render(enabled ? "im.group_info_enabled"
                : "im.group_info_disabled", null, enabled ? "已启用" : "已停用", Locale.CHINA);
        String reply = SystemMessages.render("im.group_info_reply",
                new Object[]{message.chatId(), bound, enabledText},
                "群信息\n群 ID：" + message.chatId() + "\n绑定状态：" + bound
                        + "\n启用状态：" + enabledText, Locale.CHINA);
        return Action.immediate(reply);
    }

    private Action reply(String key, String fallback) {
        return Action.immediate(SystemMessages.render(key, null, fallback, Locale.CHINA));
    }

    private void send(PlatformImChannelConfigDO config, WecomProtocol.Inbound message,
                      String text) {
        // The command callback id is the stable key so a retried reply reuses the same queue row.
        String logicalKey = message.msgId() == null || message.msgId().isBlank()
                ? null : "cmd:" + message.msgId();
        try {
            outbound.sendText(config, message.chatId(),
                    message.group() ? WecomProtocol.CHAT_TYPE_GROUP : WecomProtocol.CHAT_TYPE_SINGLE,
                    text, logicalKey);
        } catch (WecomDeliveryFailure e) {
            LOG.warn("WeCom reply failed configId={} code={} retryable={}", config.getId(),
                    e.getCode(), e.isRetryable());
        }
    }
}
