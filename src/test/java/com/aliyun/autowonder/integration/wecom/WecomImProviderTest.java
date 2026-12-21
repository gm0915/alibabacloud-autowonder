package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.ImDeliveryException;
import com.aliyun.autowonder.im.ImSendCommand;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomImProviderTest {

    private static PlatformImChannelConfigDO config() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        return config;
    }

    @Test
    void sendsPersonalNotificationsWithChatTypeSingle() {
        PlatformImChannelConfigService configs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        PlatformImChannelConfigDO config = config();
        when(configs.findEnabled("WECOM")).thenReturn(config);
        WecomImProvider provider = new WecomImProvider(configs, outbound);

        provider.send(new ImSendCommand("WECOM", "u1", "title", "body"));

        verify(outbound).sendText(config, "u1", WecomProtocol.CHAT_TYPE_SINGLE, "body", null);
        assertEquals("WECOM", provider.provider());
    }

    @Test
    void theNotificationKeyBecomesTheStableQueueKey() {
        PlatformImChannelConfigService configs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        PlatformImChannelConfigDO config = config();
        when(configs.findEnabled("WECOM")).thenReturn(config);
        WecomImProvider provider = new WecomImProvider(configs, outbound);

        provider.send(new ImSendCommand("WECOM", "u1", "title", "body", "notification-key-1"));

        verify(outbound).sendText(config, "u1", WecomProtocol.CHAT_TYPE_SINGLE, "body",
                "notify:notification-key-1");
    }

    @Test
    void missingConfigurationIsPermanentAndTransportFailuresAreRetryable() {
        PlatformImChannelConfigService configs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomImProvider provider = new WecomImProvider(configs, outbound);

        ImDeliveryException missing = assertThrows(ImDeliveryException.class,
                () -> provider.send(new ImSendCommand("WECOM", "u1", "t", "b")));
        assertFalse(missing.isRetryable());
        assertEquals("channelNotReady", missing.getProviderCode());

        PlatformImChannelConfigDO config = config();
        when(configs.findEnabled("WECOM")).thenReturn(config);
        when(outbound.sendText(any(), anyString(), anyInt(), anyString(), any()))
                .thenThrow(new WecomDeliveryFailure(true, "ackTimeout"));
        ImDeliveryException retryable = assertThrows(ImDeliveryException.class,
                () -> provider.send(new ImSendCommand("WECOM", "u1", "t", "b")));
        assertTrue(retryable.isRetryable());
        assertEquals("ackTimeout", retryable.getProviderCode());

        // An unacknowledged frame must not be retried: the provider may already have delivered it.
        org.mockito.Mockito.doThrow(WecomDeliveryFailure.unknown("ackTimeout"))
                .when(outbound).sendText(eq(config), anyString(), anyInt(), anyString(), any());
        ImDeliveryException unknownOutcome = assertThrows(ImDeliveryException.class,
                () -> provider.send(new ImSendCommand("WECOM", "u1", "t", "b")));
        assertFalse(unknownOutcome.isRetryable());
        assertTrue(unknownOutcome.isUnknown());
        assertEquals("ackTimeout", unknownOutcome.getProviderCode());

        // Restubbing a stub that throws must use do-notation so the recorder never invokes it.
        org.mockito.Mockito.doThrow(new IllegalStateException("boom"))
                .when(outbound).sendText(eq(config), anyString(), anyInt(), anyString(), any());
        ImDeliveryException unknown = assertThrows(ImDeliveryException.class,
                () -> provider.send(new ImSendCommand("WECOM", "u1", "t", "b")));
        assertTrue(unknown.isRetryable());
        assertEquals("transportFailure", unknown.getProviderCode());
    }
}