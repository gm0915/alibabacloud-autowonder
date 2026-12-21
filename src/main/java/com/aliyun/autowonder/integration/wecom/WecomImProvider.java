package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.ImDeliveryException;
import com.aliyun.autowonder.im.ImProvider;
import com.aliyun.autowonder.im.ImSendCommand;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.springframework.stereotype.Component;

/** Personal collaboration notifications use the recipient's saved WeCom userid and chat_type=1. */
@Component
public class WecomImProvider implements ImProvider {
    private static final String PROVIDER = "WECOM";

    private final PlatformImChannelConfigService configs;
    private final WecomOutboundSender outbound;

    public WecomImProvider(PlatformImChannelConfigService configs,
                           WecomOutboundSender outbound) {
        this.configs = configs;
        this.outbound = outbound;
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public void send(ImSendCommand command) {
        PlatformImChannelConfigDO config = configs.findEnabled(PROVIDER);
        if (config == null) {
            throw new ImDeliveryException(PROVIDER, false, "channelNotReady", null, null);
        }
        try {
            outbound.sendText(config, command.externalUserId(), WecomProtocol.CHAT_TYPE_SINGLE,
                    command.markdown(), notificationKey(command.logicalKey()));
        } catch (WecomDeliveryFailure e) {
            throw new ImDeliveryException(PROVIDER, e.isRetryable(), e.isUnknown(), e.getCode(),
                    null, e);
        } catch (RuntimeException e) {
            throw new ImDeliveryException(PROVIDER, true, "transportFailure", null, e);
        }
    }

    /** A notification task key becomes the stable queue key so a retry never sends twice. */
    private static String notificationKey(String logicalKey) {
        if (logicalKey == null || logicalKey.isBlank()) {
            return null;
        }
        return "notify:" + logicalKey;
    }
}