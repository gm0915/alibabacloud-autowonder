package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.conversation.AgentConversationDO;
import com.aliyun.autowonder.conversation.AgentConversationTurnDao;
import com.aliyun.autowonder.conversation.ConversationChannelSink;
import com.aliyun.autowonder.conversation.ImDeliveryFailedException;
import com.aliyun.autowonder.conversation.ImDeliveryRetryableException;
import com.aliyun.autowonder.conversation.ImDeliveryTargetChangedException;
import com.aliyun.autowonder.conversation.ImDeliveryUnknownException;
import com.aliyun.autowonder.im.ImDeliveryFence;
import com.aliyun.autowonder.im.ImRouteSnapshot;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Objects;

/** Delivers agent replies to the original WeCom group only while its route is unchanged. */
@Component
public class WecomChannelSink implements ConversationChannelSink {
    private static final Logger LOG = LoggerFactory.getLogger(WecomChannelSink.class);
    private static final String WECOM = "WECOM";
    private static final String ENABLED = "ENABLED";
    static final String DELIVERY_FAILED = "企业微信回复失败，请检查机器人连接与被绑定的群";

    private final AgentConversationTurnDao turns;
    private final WecomBindingDao bindings;
    private final ObjectMapper json;
    private final PlatformImChannelConfigService imConfigs;
    private final WecomOutboundSender outbound;
    private final ImDeliveryFence fence;
    private final WecomCallbackStreams streams;

    public WecomChannelSink(AgentConversationTurnDao turns, WecomBindingDao bindings,
                            ObjectMapper json, PlatformImChannelConfigService imConfigs,
                            WecomOutboundSender outbound) {
        this(turns, bindings, json, imConfigs, outbound, null, null);
    }

    @Autowired
    public WecomChannelSink(AgentConversationTurnDao turns, WecomBindingDao bindings,
                            ObjectMapper json, PlatformImChannelConfigService imConfigs,
                            WecomOutboundSender outbound, ImDeliveryFence fence, WecomCallbackStreams streams) {
        this.streams = streams;
        this.turns = turns;
        this.bindings = bindings;
        this.json = json;
        this.imConfigs = imConfigs;
        this.outbound = outbound;
        this.fence = fence;
    }

    @Override
    public String channel() {
        return WECOM;
    }

    @Override
    public void deliverReply(AgentConversationDO conv, String reply, String sourceExternalMsgId) {
        WecomBinding[] target = new WecomBinding[1];
        try {
            var pending = fence == null
                    ? deliverInWindow(conv, reply, sourceExternalMsgId, false, target)
                    : fence.run(() -> deliverInWindow(conv, reply, sourceExternalMsgId, true, target));
            // Only socket sends wait for an acknowledgement, outside the delivery fence.
            if (pending != null) {
                outbound.complete(pending);
            }
            writeHealth(target[0], null);
        } catch (ImDeliveryTargetChangedException e) {
            throw e;
        } catch (RuntimeException e) {
            writeHealth(target[0], DELIVERY_FAILED);
            throw classify(e);
        }
    }

    private WecomOutboundSender.Delivery deliverInWindow(AgentConversationDO conv, String reply,
                                                         String sourceExternalMsgId, boolean fenced,
                                                         WecomBinding[] target) {
        var turn = turns.findByExternalMsgId(conv.getTenantId(), sourceExternalMsgId);
        if (turn == null || !conv.getId().equals(turn.getConversationId())) {
            throw new ImDeliveryTargetChangedException("企业微信回复缺少原消息上下文");
        }
        final WecomSourceContext source;
        try {
            source = json.readValue(turn.getSourceContext(), WecomSourceContext.class);
        } catch (Exception e) {
            throw new ImDeliveryTargetChangedException("企业微信消息上下文无效");
        }
        if (source == null || !source.messageId().equals(sourceExternalMsgId)
                || !source.groupId().equals(conv.getChannelConversationId())) {
            throw new ImDeliveryTargetChangedException("企业微信消息上下文不匹配");
        }
        WecomBinding binding = fenced
                ? bindings.findForUpdate(conv.getTenantId(), source.bindingId())
                : bindings.find(conv.getTenantId(), source.bindingId());
        target[0] = binding;
        PlatformImChannelConfigDO config = fenced
                ? imConfigs.lockNotifyForDelivery(WECOM) : imConfigs.findNotify(WECOM);
        String invalid = targetInvalid(conv, source, binding, config);
        if (invalid != null) {
            throw new ImDeliveryTargetChangedException(invalid);
        }
        if (!PlatformImChannelConfigService.isLongConnection(config)) {
            streams.finish(config, source.groupId(), source.messageId(), source.userId(), reply);
            return null;
        }
        return outbound.dispatch(config, source.groupId(), WecomProtocol.CHAT_TYPE_GROUP, reply,
                "reply:" + sourceExternalMsgId);
    }

    private String targetInvalid(AgentConversationDO conv, WecomSourceContext source,
                                 WecomBinding binding, PlatformImChannelConfigDO config) {
        if (binding == null) {
            return "企业微信群绑定已删除";
        }
        if (!Objects.equals(binding.getTenantId(), conv.getTenantId())) {
            return "企业微信群绑定空间已变更";
        }
        if (!ENABLED.equals(binding.getStatus())) {
            return "企业微信群绑定已停用";
        }
        if (!Objects.equals(binding.getAgentId(), conv.getAgentId())) {
            return "企业微信群绑定数字人已变更";
        }
        ImRouteSnapshot snapshot = source.route();
        if (snapshot == null || !snapshot.shared()) {
            return "企业微信消息缺少路由快照，未投递";
        }
        if (!Objects.equals(binding.getId(), snapshot.bindingId())
                || !Objects.equals(binding.getTenantId(), snapshot.tenantId())
                || !Objects.equals(binding.getAgentId(), snapshot.agentId())
                || !Objects.equals(binding.getPlatformConfigId(), snapshot.platformConfigId())
                || !Objects.equals(binding.getGroupId(), snapshot.groupId())
                || routeVersion(binding) != snapshot.bindingRouteVersion()) {
            return "企业微信群绑定路由已变更";
        }
        if (config == null || !Objects.equals(config.getId(), snapshot.platformConfigId())) {
            return "企业微信机器人配置已删除或变更";
        }
        if (!WECOM.equals(config.getProvider())) {
            return "企业微信渠道已变更";
        }
        if (!Integer.valueOf(1).equals(config.getEnabled())) {
            return "企业微信机器人已停用";
        }
        if (routeVersion(config) != snapshot.configRouteVersion()) {
            return "企业微信机器人路由已变更";
        }
        return null;
    }

    private void writeHealth(WecomBinding binding, String error) {
        if (binding == null) {
            return;
        }
        try {
            bindings.health(binding, error);
        } catch (RuntimeException e) {
            LOG.warn("wecom binding health write failed bindingId={} errorType={}", binding.getId(),
                    e.getClass().getSimpleName());
        }
    }

    private RuntimeException classify(RuntimeException failure) {
        if (failure instanceof ImDeliveryFailedException
                || failure instanceof ImDeliveryRetryableException
                || failure instanceof ImDeliveryUnknownException
                || failure instanceof ImDeliveryTargetChangedException) {
            return failure;
        }
        String message = failure.getMessage() == null ? failure.getClass().getSimpleName()
                : failure.getMessage();
        if (failure instanceof WecomDeliveryFailure wecom) {
            return switch (wecom.getCategory()) {
                case UNKNOWN -> new ImDeliveryUnknownException(message, failure);
                case AUTH_FAILED, TARGET_INVALID, PERMANENT ->
                        new ImDeliveryFailedException(message, failure);
                default -> new ImDeliveryRetryableException(message, failure);
            };
        }
        if (failure instanceof IllegalArgumentException) {
            return new ImDeliveryFailedException(message, failure);
        }
        return new ImDeliveryUnknownException(message, failure);
    }

    private static long routeVersion(WecomBinding binding) {
        return binding.getRouteVersion() == null ? 0 : binding.getRouteVersion();
    }

    private static long routeVersion(PlatformImChannelConfigDO config) {
        return config.getRouteVersion() == null ? 0 : config.getRouteVersion();
    }
}
