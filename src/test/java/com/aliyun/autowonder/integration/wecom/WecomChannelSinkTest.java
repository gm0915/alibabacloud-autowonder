package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.conversation.AgentConversationDO;
import com.aliyun.autowonder.conversation.AgentConversationTurnDO;
import com.aliyun.autowonder.conversation.AgentConversationTurnDao;
import com.aliyun.autowonder.conversation.ImDeliveryRetryableException;
import com.aliyun.autowonder.conversation.ImDeliveryTargetChangedException;
import com.aliyun.autowonder.im.ImRouteSnapshot;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomChannelSinkTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static PlatformImChannelConfigDO config() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setPurpose("NOTIFY");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        config.setRouteVersion(2L);
        return config;
    }

    private static WecomBinding binding() {
        WecomBinding binding = new WecomBinding();
        binding.setId(1L);
        binding.setTenantId(1L);
        binding.setPlatformConfigId(9L);
        binding.setGroupId("wr-1");
        binding.setAgentId(7L);
        binding.setStatus("ENABLED");
        binding.setRouteVersion(3L);
        return binding;
    }

    private static ImRouteSnapshot snapshot() {
        return ImRouteSnapshot.shared("WECOM", 1L, 9L, 3L, 2L, 1L, 7L, "wr-1", 1L,
                1730000000000L);
    }

    private static AgentConversationTurnDO turn(String source) {
        AgentConversationTurnDO turn = new AgentConversationTurnDO();
        turn.setConversationId(5L);
        turn.setSourceContext(source);
        return turn;
    }

    private static AgentConversationDO conversation() {
        AgentConversationDO conv = new AgentConversationDO();
        conv.setId(5L);
        conv.setTenantId(1L);
        conv.setAgentId(7L);
        conv.setChannel("WECOM");
        conv.setChannelConversationId("wr-1");
        return conv;
    }

    @Test
    void httpAnswersOnlyCompleteTheOriginalStream() throws Exception {
        var turns = mock(AgentConversationTurnDao.class);
        var bindings = mock(WecomBindingDao.class);
        var configs = mock(PlatformImChannelConfigService.class);
        var outbound = mock(WecomOutboundSender.class);
        var streams = mock(WecomCallbackStreams.class);
        var config = config();
        config.setSubscriptionMode("HTTP");
        var source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding());
        when(configs.findNotify("WECOM")).thenReturn(config);
        var sink = new WecomChannelSink(turns, bindings, JSON, configs, outbound, null, streams);
        sink.deliverReply(conversation(), "reply", "m1");
        verify(streams).finish(config, "wr-1", "m1", "u1", "reply");
        org.mockito.Mockito.verifyNoInteractions(outbound);
        config.setRouteVersion(3L);
        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "late reply", "m1"));
        org.mockito.Mockito.verifyNoMoreInteractions(streams);
    }

    @Test
    void deliversTheReplyToTheOriginalGroupWhileTheRouteIsUnchanged() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding());
        PlatformImChannelConfigDO config = config();
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        sink.deliverReply(conversation(), "answer", "m1");

        verify(outbound).dispatch(config, "wr-1", WecomProtocol.CHAT_TYPE_GROUP, "answer", "reply:m1");
        verify(bindings).health(binding(), null);
    }

    @Test
    void refusesToDeliverAfterTheBindingTargetChanged() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        WecomBinding changed = binding();
        changed.setAgentId(8L);
        when(bindings.find(1L, 1L)).thenReturn(changed);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
        verify(outbound, never()).dispatch(any(), anyString(), anyInt(), anyString(), anyString());
    }

    @Test
    void classifiesRetryableTransportFailures() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding());
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(outbound.dispatch(any(), anyString(), anyInt(), anyString(), anyString()))
                .thenThrow(new WecomDeliveryFailure(true, "ackTimeout"));
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        assertThrows(ImDeliveryRetryableException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
        verify(bindings).health(binding(), WecomChannelSink.DELIVERY_FAILED);
    }

    @Test
    void unacknowledgedSendIsUnknownAndNeverRetried() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding());
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        org.mockito.Mockito.doThrow(WecomDeliveryFailure.unknown("ackTimeout"),
                        WecomDeliveryFailure.authFailed("auth40001"))
                .when(outbound).dispatch(any(), anyString(), anyInt(), anyString(), anyString());
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        assertThrows(com.aliyun.autowonder.conversation.ImDeliveryUnknownException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
        assertThrows(com.aliyun.autowonder.conversation.ImDeliveryFailedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
    }

    @Test
    void missingSourceContextIsTreatedAsATargetChange() {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomChannelSink sink = new WecomChannelSink(turns, mock(WecomBindingDao.class), JSON,
                mock(PlatformImChannelConfigService.class), mock(WecomOutboundSender.class));

        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
        assertEquals("WECOM", sink.channel());
    }

    @Test
    void invalidOrMismatchedSourceContextIsRejected() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomChannelSink sink = new WecomChannelSink(turns, mock(WecomBindingDao.class), JSON,
                mock(PlatformImChannelConfigService.class), mock(WecomOutboundSender.class));
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn("{not-json"));
        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));

        WecomSourceContext otherGroup = new WecomSourceContext(1L, 9L, "wr-2", "m1", "u1",
                snapshot());
        when(turns.findByExternalMsgId(1L, "m1"))
                .thenReturn(turn(JSON.writeValueAsString(otherGroup)));
        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));

        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(null);
        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
    }

    @Test
    void staleConfigRouteIsRejected() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding());
        PlatformImChannelConfigDO config = config();
        config.setRouteVersion(99L);
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
    }

    @Test
    void classifiesPermanentAndUnknownFailures() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding());
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        when(outbound.dispatch(any(), anyString(), anyInt(), anyString(), anyString()))
                .thenThrow(new WecomDeliveryFailure(false, "invalidTarget"));
        assertThrows(com.aliyun.autowonder.conversation.ImDeliveryFailedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));

        org.mockito.Mockito.doThrow(new IllegalArgumentException("bad target"))
                .when(outbound).dispatch(any(), anyString(), anyInt(), anyString(), anyString());
        assertThrows(com.aliyun.autowonder.conversation.ImDeliveryFailedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));

        org.mockito.Mockito.doThrow(new RuntimeException("opaque"))
                .when(outbound).dispatch(any(), anyString(), anyInt(), anyString(), anyString());
        assertThrows(com.aliyun.autowonder.conversation.ImDeliveryUnknownException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
    }

    @Test
    void fencedDeliveryLocksTheBindingAndSharedConfig() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        com.aliyun.autowonder.im.ImDeliveryFence fence =
                mock(com.aliyun.autowonder.im.ImDeliveryFence.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.findForUpdate(1L, 1L)).thenReturn(binding());
        PlatformImChannelConfigDO config = config();
        when(imConfigs.lockNotifyForDelivery("WECOM")).thenReturn(config);
        var pending = new WecomOutboundSender.Delivery(9L, "reply:m1", null);
        when(outbound.dispatch(config, "wr-1", WecomProtocol.CHAT_TYPE_GROUP, "answer", "reply:m1"))
                .thenReturn(pending);
        when(fence.run(any())).thenAnswer(invocation ->
                ((java.util.function.Supplier<?>) invocation.getArgument(0)).get());
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound, fence, null);

        sink.deliverReply(conversation(), "answer", "m1");

        verify(outbound).dispatch(config, "wr-1", WecomProtocol.CHAT_TYPE_GROUP, "answer", "reply:m1");
        verify(imConfigs).lockNotifyForDelivery("WECOM");
        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(fence, outbound);
        inOrder.verify(fence).run(any());
        inOrder.verify(outbound).complete(pending);
    }

    @Test
    void healthWriteFailuresNeverMaskTheReplyResult() throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot());
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding());
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(bindings).health(any(), org.mockito.ArgumentMatchers.isNull());
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        sink.deliverReply(conversation(), "answer", "m1");

        verify(outbound).dispatch(any(), org.mockito.ArgumentMatchers.eq("wr-1"),
                org.mockito.ArgumentMatchers.eq(WecomProtocol.CHAT_TYPE_GROUP), anyString(),
                anyString());
    }

    private static void assertTargetChanged(WecomBinding binding, PlatformImChannelConfigDO config,
                                            ImRouteSnapshot snapshot) throws Exception {
        AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundSender outbound = mock(WecomOutboundSender.class);
        WecomSourceContext source = new WecomSourceContext(1L, 9L, "wr-1", "m1", "u1", snapshot);
        when(turns.findByExternalMsgId(1L, "m1")).thenReturn(turn(JSON.writeValueAsString(source)));
        when(bindings.find(1L, 1L)).thenReturn(binding);
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomChannelSink sink = new WecomChannelSink(turns, bindings, JSON, imConfigs, outbound);

        assertThrows(ImDeliveryTargetChangedException.class,
                () -> sink.deliverReply(conversation(), "answer", "m1"));
        verify(outbound, never()).dispatch(any(), anyString(), anyInt(), anyString(), anyString());
    }

    @Test
    void rejectsEveryRouteInvariantViolation() throws Exception {
        WecomBinding foreign = binding();
        foreign.setTenantId(2L);
        assertTargetChanged(foreign, config(), snapshot());

        WecomBinding disabled = binding();
        disabled.setStatus("DISABLED");
        assertTargetChanged(disabled, config(), snapshot());

        assertTargetChanged(binding(), null, snapshot());

        PlatformImChannelConfigDO otherProvider = config();
        otherProvider.setProvider("DINGTALK");
        assertTargetChanged(binding(), otherProvider, snapshot());

        PlatformImChannelConfigDO disabledConfig = config();
        disabledConfig.setEnabled(0);
        assertTargetChanged(binding(), disabledConfig, snapshot());

        ImRouteSnapshot legacy = ImRouteSnapshot.legacy("WECOM", 1L, 3L, 1L, 7L, 1L, 1L);
        assertTargetChanged(binding(), config(), legacy);
    }
}
