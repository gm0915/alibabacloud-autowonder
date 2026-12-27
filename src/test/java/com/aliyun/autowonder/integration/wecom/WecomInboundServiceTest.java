package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomInboundServiceTest {

    private static PlatformImChannelConfigDO config() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setPurpose("NOTIFY");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        return config;
    }

    private static WecomProtocol.Inbound group(String text) {
        return new WecomProtocol.Inbound("m1", "wr-1", "group", "u1", text,
                1730000000000L);
    }

    private static WecomProtocol.Inbound single(String text) {
        return new WecomProtocol.Inbound("m2", "single-chat", "single", "u1", text,
                1730000000000L);
    }

    private static WecomBinding binding(String status) {
        WecomBinding binding = new WecomBinding();
        binding.setId(1L);
        binding.setTenantId(1L);
        binding.setPlatformConfigId(9L);
        binding.setGroupId("wr-1");
        binding.setAgentId(7L);
        binding.setStatus(status);
        binding.setRouteVersion(0L);
        return binding;
    }

    @Test
    void groupInfoCommandRepliesWithTheChatIdBeforeAnyBindingExists() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomInbox inbox = mock(WecomInbox.class);
        ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        when(admission.allowsManagement("WECOM")).thenReturn(true);
        when(bindings.findShared(9L, "wr-1")).thenReturn(binding("ENABLED"));
        WecomInboundService service = new WecomInboundService(bindings, inbox, admission, outbound, new WecomInboundRouter());

        service.handle(config(), group("@Bot 群信息"));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(outbound).sendText(any(), eq("wr-1"), eq(2), text.capture(), key.capture());
        assertTrue(text.getValue().contains("wr-1"));
        assertEquals("cmd:m1", key.getValue());
        verify(inbox, never()).accept(any(), any(), anyString());
    }

    @Test
    void personalMyIdCommandEchoesOnlyTheSenderUserId() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomInbox inbox = mock(WecomInbox.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(bindings, inbox,
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());

        service.handle(config(), single("我的ID"));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(outbound).sendText(any(), eq("single-chat"), eq(1), text.capture(), anyString());
        assertTrue(text.getValue().contains("u1"));
        verify(inbox, never()).accept(any(), any(), anyString());
    }

    @Test
    void privateMyIdWithoutChatIdRepliesOnlyToTheSender() {
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInbox inbox = mock(WecomInbox.class);
        var service = new WecomInboundService(mock(WecomBindingService.class), inbox,
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());
        String frame = """
                {"cmd":"aibot_msg_callback","body":{"msgid":"m3","chattype":"single",
                 "from":{"userid":"MemberA"},"msgtype":"text","text":{"content":"我的ID"}}}
                """;
        service.handle(config(), WecomProtocol.parseInbound(frame));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(outbound).sendText(any(), eq("MemberA"), eq(1), text.capture(), eq("cmd:m3"));
        assertTrue(text.getValue().contains("MemberA"));
        verify(inbox, never()).accept(any(), any(), anyString());
    }

    @Test
    void groupMyIdCommandPointsToThePrivateChatInsteadOfLeakingTheUserId() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(bindings, mock(WecomInbox.class),
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());

        service.handle(config(), group("@Bot 我的ID"));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(outbound).sendText(any(), eq("wr-1"), eq(2), text.capture(), anyString());
        assertTrue(text.getValue().contains("私聊"));
        assertTrue(!text.getValue().contains("u1"));
    }

    @Test
    void unboundAndDisabledGroupsNeverStartAnAgent() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomInbox inbox = mock(WecomInbox.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(bindings, inbox,
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());

        service.handle(config(), group("@Bot 帮我看看"));
        verify(inbox, never()).accept(any(), any(), anyString());

        when(bindings.findShared(9L, "wr-1")).thenReturn(binding("DISABLED"));
        service.handle(config(), group("@Bot 帮我看看"));
        verify(inbox, never()).accept(any(), any(), anyString());

        when(bindings.findShared(9L, "wr-1")).thenReturn(binding("ENABLED"));
        service.handle(config(), group("@Bot 帮我看看"));
        verify(inbox).accept(any(), any(), eq("帮我看看"));
    }

    @Test
    void replyFailuresDoNotEscapeTheSocketReader() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        when(outbound.sendText(any(), anyString(), anyInt(), anyString(), anyString()))
                .thenThrow(new WecomDeliveryFailure(true, "connectionUnavailable"));
        WecomInboundService service = new WecomInboundService(bindings, mock(WecomInbox.class),
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());

        service.handle(config(), single("我的ID"));

        verify(outbound).sendText(any(), anyString(), anyInt(), anyString(), anyString());
    }

    @Test
    void nonCommandPrivateTextIsIgnoredAndUnknownCommandsDoNotReply() {
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(mock(WecomBindingService.class),
                mock(WecomInbox.class), mock(ImChannelAdmissionService.class), outbound,
                new WecomInboundRouter());

        service.handle(config(), single("随便聊聊"));
        service.handle(config(), single("用户ID"));
        service.handle(config(), new WecomProtocol.Inbound("m3", "g", "unknown", null, "hi", 0));

        verify(outbound, never()).sendText(any(), anyString(), anyInt(), anyString(), anyString());
    }

    @Test
    void legacyBindingCommandOnlyReturnsGuidance() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(bindings, mock(WecomInbox.class),
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());

        service.handle(config(), group("@Bot 绑定"));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(outbound).sendText(any(), eq("wr-1"), eq(2), text.capture(), anyString());
        assertTrue(text.getValue().contains("群确认已取消"));
        verify(bindings, never()).findShared(any(), anyString());
    }

    @Test
    void groupInfoIsIgnoredWhenAnotherChannelIsSelected() {
        ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        when(admission.allowsManagement("WECOM")).thenReturn(false);
        WecomInboundService service = new WecomInboundService(mock(WecomBindingService.class),
                mock(WecomInbox.class), admission, outbound, new WecomInboundRouter());

        service.handle(config(), group("@Bot 群信息"));

        verify(outbound, never()).sendText(any(), anyString(), anyInt(), anyString(), anyString());
    }

    @Test
    void unmentionedGroupTextNeverRepliesOrStartsAnAgent() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomInbox inbox = mock(WecomInbox.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(bindings, inbox,
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());

        service.handle(config(), group("群信息"));
        service.handle(config(), group("帮我看看"));

        verify(outbound, never()).sendText(any(), anyString(), anyInt(), anyString(), anyString());
        verify(inbox, never()).accept(any(), any(), anyString());
        verify(bindings, never()).findShared(any(), anyString());
    }

    @Test
    void repeatedCallbacksForTheSameMessageAreDropped() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
        when(admission.allowsManagement("WECOM")).thenReturn(true);
        WecomInboundDeduplicator deduplicator = mock(WecomInboundDeduplicator.class);
        when(deduplicator.firstSeen(9L, "m1")).thenReturn(false, true);
        WecomInboundService service = new WecomInboundService(bindings, mock(WecomInbox.class),
                admission, outbound, new WecomInboundRouter());
        service.setDeduplicator(deduplicator);

        service.handle(config(), group("@Bot 群信息"));
        verify(outbound, never()).sendText(any(), anyString(), anyInt(), anyString(), anyString());

        service.handle(config(), group("@Bot 群信息"));
        verify(outbound).sendText(any(), eq("wr-1"), eq(2), anyString(), anyString());
    }

    @Test
    void missingSenderUserIdOnPrivateCommandReturnsActionableFailure() {
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(mock(WecomBindingService.class),
                mock(WecomInbox.class), mock(ImChannelAdmissionService.class), outbound,
                new WecomInboundRouter());
        WecomProtocol.Inbound missingUser = new WecomProtocol.Inbound("m2", "single-chat",
                "single", null, "我的ID", 1L);

        service.handle(config(), missingUser);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(outbound).sendText(any(), eq("single-chat"), eq(1), text.capture(), anyString());
        assertTrue(text.getValue().contains("无法获取"));
    }

    @Test
    void aBlankCallbackIdFallsBackToNoStableKey() {
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundService service = new WecomInboundService(mock(WecomBindingService.class),
                mock(WecomInbox.class), mock(ImChannelAdmissionService.class), outbound,
                new WecomInboundRouter());
        WecomProtocol.Inbound blankId = new WecomProtocol.Inbound(" ", "single-chat", "single",
                "u1", "我的ID", 1L);

        service.handle(config(), blankId);

        verify(outbound).sendText(any(), eq("single-chat"), eq(1), anyString(),
                org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void unexpectedReplyFailuresAreContained() {
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        when(outbound.sendText(any(), anyString(), anyInt(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("boom"));
        WecomInboundService service = new WecomInboundService(mock(WecomBindingService.class),
                mock(WecomInbox.class), mock(ImChannelAdmissionService.class), outbound,
                new WecomInboundRouter());

        service.handle(config(), single("我的ID"));
        service.handle(null, single("我的ID"));
        service.handle(config(), new WecomProtocol.Inbound("m", "c", "group", "u", null, 1L));

        verify(outbound).sendText(any(), anyString(), anyInt(), anyString(), anyString());
    }

    @Test
    void nullMessagesBareMentionsAndDuplicateLongConnectionCommandsAreIgnored() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        WecomInbox inbox = mock(WecomInbox.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomInboundDeduplicator deduplicator = mock(WecomInboundDeduplicator.class);
        when(deduplicator.firstSeen(9L, "m1")).thenReturn(false);
        when(deduplicator.firstSeen(9L, "m2")).thenReturn(false);
        PlatformImChannelConfigDO config = config();
        config.setSubscriptionMode("LONG_CONNECTION");
        WecomInboundService service = new WecomInboundService(bindings, inbox,
                mock(ImChannelAdmissionService.class), outbound, new WecomInboundRouter());
        service.setDeduplicator(deduplicator);

        service.handle(config, null);
        service.handle(config, group("@Bot"));
        service.handle(config, group("@Bot 绑定"));
        service.handle(config, group("@Bot 我的ID"));
        service.handle(config, single("我的ID"));

        verify(deduplicator, org.mockito.Mockito.times(2)).firstSeen(9L, "m1");
        verify(deduplicator).firstSeen(9L, "m2");
        verify(outbound, never()).sendText(any(), anyString(), anyInt(), anyString(), anyString());
        verify(inbox, never()).accept(any(), any(), anyString());
    }

    @Test
    void groupInfoReportsUnboundAndDisabledStates() {
        WecomBindingService bindings = mock(WecomBindingService.class);
        ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        when(admission.allowsManagement("WECOM")).thenReturn(true);
        WecomInboundService service = new WecomInboundService(bindings, mock(WecomInbox.class),
                admission, outbound, new WecomInboundRouter());

        service.handle(config(), group("@Bot 群信息"));
        when(bindings.findShared(9L, "wr-1")).thenReturn(binding("DISABLED"));
        service.handle(config(), group("@Bot 群信息"));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(outbound, org.mockito.Mockito.times(2)).sendText(any(), eq("wr-1"), eq(2), text.capture(), anyString());
        assertTrue(text.getAllValues().get(0).contains("未绑定"));
        assertTrue(text.getAllValues().get(1).contains("已停用"));
    }
}
