package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.ImGroupChatCredentials;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomLongConnectionClientManagerTest {

    private static PlatformImChannelConfigDO config(long id, String appKey) {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(id);
        config.setProvider("WECOM");
        config.setPurpose("NOTIFY");
        config.setEnabled(1);
        config.setAppKey(appKey);
        config.setCredentialRef("kms://wecom");
        config.setRouteVersion(3L);
        return config;
    }

    private static WecomConnectionLeaseStore.Lease lease(long configId) {
        return new WecomConnectionLeaseStore.Lease(configId, "this-instance", 1L, 3L,
                "this-instance|1|3");
    }

    private static WecomConnectionLeaseStore grantingLeaseStore() {
        WecomConnectionLeaseStore store = mock(WecomConnectionLeaseStore.class);
        when(store.acquireOrRenew(any(), anyLong()))
                .thenAnswer(invocation -> lease(invocation.getArgument(0)));
        when(store.isCurrent(any())).thenReturn(true);
        return store;
    }

    private static WecomConnectionLeaseStore denyingLeaseStore() {
        WecomConnectionLeaseStore store = mock(WecomConnectionLeaseStore.class);
        when(store.acquireOrRenew(any(), anyLong())).thenReturn(null);
        when(store.isCurrent(any())).thenReturn(false);
        return store;
    }

    private static WecomLongConnectionClientManager manager(
            PlatformImChannelConfigService imConfigs, WecomConnectionStatusStore statusStore,
            WecomSocketTransportFactory factory, WecomConnectionLeaseStore leaseStore,
            long ackTimeoutMs, MutableClock clock) {
        return manager(imConfigs, statusStore, factory, leaseStore, ackTimeoutMs, clock,
                Runnable::run);
    }

    private static WecomLongConnectionClientManager manager(
            PlatformImChannelConfigService imConfigs, WecomConnectionStatusStore statusStore,
            WecomSocketTransportFactory factory, WecomConnectionLeaseStore leaseStore,
            long ackTimeoutMs, MutableClock clock, java.util.concurrent.Executor executor) {
        return new WecomLongConnectionClientManager(imConfigs, statusStore, factory, leaseStore,
                ackTimeoutMs, new WecomLongConnectionClientManager.Tuning(10L, 20L, 5L, 10L),
                clock, executor);
    }

    @Test
    void switchingToCallbackClosesTheSocketAndStopsReconnecting() {
        var configs = mock(PlatformImChannelConfigService.class);
        var factory = mock(WecomSocketTransportFactory.class);
        var transport = mock(WecomSocketTransport.class);
        var config = config(9L, "bot-1");
        when(configs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret", null, null));
        when(factory.create(anyString())).thenReturn(transport);
        var manager = new WecomLongConnectionClientManager(configs,
                mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 50);
        manager.start(config);
        assertTrue(manager.isConnected(9L));
        config.setSubscriptionMode("HTTP");
        manager.reconcile(config);
        manager.start(config);
        verify(transport).close();
        verify(factory).create(anyString());
        assertFalse(manager.isConnected(9L));
    }

    @Test
    void startsTheSingleConnectionAndSendsTextAfterAcknowledgement() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL)).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 500L, new MutableClock());

        manager.start(config);
        transport.listener.onOpen();
        assertTrue(transport.sent.get(0).contains("aibot_subscribe"));
        assertTrue(transport.sent.get(0).contains("secret-1"));
        transport.ack("subscribe", 0);
        verify(statusStore).markConnected(any());
        assertTrue(manager.isOwner(9L));

        transport.autoAck = true;
        manager.sendText(9L, "wr-group", WecomProtocol.CHAT_TYPE_GROUP, "hello");
        var body = WecomProtocol.parse(transport.sent.get(transport.sent.size() - 1)).path("body");
        assertEquals("markdown", body.path("msgtype").asText());
        assertEquals("hello", body.path("markdown").path("content").asText());

        manager.stopAll();
        assertTrue(transport.closed);
    }

    @Test
    void theSpringVisibleConstructorAcceptsTheConfiguredUrl() {
        WecomLongConnectionClientManager manager = new WecomLongConnectionClientManager(
                mock(PlatformImChannelConfigService.class),
                mock(WecomConnectionStatusStore.class),
                mock(WecomSocketTransportFactory.class),
                grantingLeaseStore(),
                5000L, 25000L, 90000L, 2000L, 60000L, "ws://127.0.0.1:19550/wecom-stub");

        assertFalse(manager.isConnected(9L));
        manager.stopAll();
        manager.shutdownInboundExecutor();
    }

    @Test
    void connectsToTheConfiguredLongConnectionUrlInsteadOfTheFixedDefault() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        String stubUrl = "ws://127.0.0.1:19550/wecom-stub";
        when(factory.create(stubUrl)).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = new WecomLongConnectionClientManager(
                imConfigs, statusStore, factory, grantingLeaseStore(), 500L,
                new WecomLongConnectionClientManager.Tuning(10L, 20L, 5L, 10L),
                new MutableClock(), Runnable::run, stubUrl);

        manager.start(config);
        verify(factory).create(stubUrl);
        transport.listener.onOpen();

        assertTrue(transport.sent.get(0).contains("aibot_subscribe"));
    }

    @Test
    void reportsUnknownWhenTheSendAcknowledgementNeverArrives() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL)).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());

        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> manager.sendText(9L, "u1", WecomProtocol.CHAT_TYPE_SINGLE, "hello"));
        assertEquals("ackTimeout", failure.getCode());
        assertEquals(WecomDeliveryFailure.Category.UNKNOWN, failure.getCategory());
        assertFalse(failure.isRetryable());
    }

    @Test
    void rejectsSendingWithoutAnOwnedConnectionOrBeforeSubscription() throws Exception {
        WecomLongConnectionClientManager manager = manager(mock(PlatformImChannelConfigService.class),
                mock(WecomConnectionStatusStore.class), mock(WecomSocketTransportFactory.class),
                grantingLeaseStore(), 30L, new MutableClock());

        WecomDeliveryFailure missing = assertThrows(WecomDeliveryFailure.class,
                () -> manager.sendText(1L, "u1", WecomProtocol.CHAT_TYPE_SINGLE, "hello"));
        assertEquals("connectionUnavailable", missing.getCode());
        assertTrue(missing.isRetryable());

        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager pendingSubscription = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 30L,
                new MutableClock());
        pendingSubscription.start(config);

        WecomDeliveryFailure notReady = assertThrows(WecomDeliveryFailure.class,
                () -> pendingSubscription.sendText(9L, "u1", 1, "hello"));
        assertEquals("connectionNotReady", notReady.getCode());
        assertTrue(notReady.isRetryable());
        assertFalse(pendingSubscription.isOwner(9L));
    }

    @Test
    void aNodeWithoutTheLeaseNeverSubscribes() {
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        WecomLongConnectionClientManager manager = manager(mock(PlatformImChannelConfigService.class),
                mock(WecomConnectionStatusStore.class), factory, denyingLeaseStore(), 30L,
                new MutableClock());

        manager.reconcile(config(9L, "bot-1"));

        verify(factory, never()).create(anyString());
        assertFalse(manager.isConnected(9L));
    }

    @Test
    void losingTheLeaseClosesTheOwnedConnection() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionLeaseStore leaseStore = grantingLeaseStore();
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, leaseStore, 30L,
                new MutableClock());
        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);

        org.mockito.Mockito.doReturn(null).when(leaseStore).acquireOrRenew(any(), anyLong());
        manager.reconcile(config);

        assertFalse(manager.isConnected(9L));
        assertTrue(transport.closed);
    }

    @Test
    void dispatchesInboundOnlyWhileTheStoredConfigStillMatches() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL)).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomInboundService inbound = mock(WecomInboundService.class);
        WecomInboundRouter router = new WecomInboundRouter();
        router.register(inbound);
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 100L, new MutableClock());
        manager.setInboundRouter(router);

        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);
        String message = "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m1\","
                + "\"chatid\":\"wr-1\",\"chattype\":\"group\",\"msgtype\":\"text\","
                + "\"text\":{\"content\":\"@bot 群信息\"},\"from\":{\"userid\":\"u1\"},"
                + "\"create_time\":1730000000000}}";
        transport.listener.onText(message);
        verify(inbound).handle(any(), any());

        PlatformImChannelConfigDO other = config(10L, "bot-1");
        when(imConfigs.findNotify("WECOM")).thenReturn(other);
        transport.listener.onText(message);
        verify(inbound, never()).handle(org.mockito.ArgumentMatchers.eq(other), any());

        var switchedBack = config(9L, "bot-1");
        switchedBack.setRouteVersion(5L);
        when(imConfigs.findNotify("WECOM")).thenReturn(switchedBack);
        transport.listener.onText(message);
        verify(inbound, never()).handle(org.mockito.ArgumentMatchers.eq(switchedBack), any());
        var replacement = new FakeTransport();
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL)).thenReturn(replacement);
        when(imConfigs.decryptNotifyCredentials(switchedBack))
                .thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        manager.reconcile(switchedBack);
        assertTrue(transport.closed);
        replacement.listener.onOpen();
        replacement.ack("subscribe", 0);
        replacement.listener.onText(message);
        verify(inbound).handle(org.mockito.ArgumentMatchers.eq(switchedBack), any());
        manager.stopAll();
    }

    @Test
    void missingEventTimeUsesSocketReceiptBeforeAsyncDispatchAndPreservesExplicitTimes() {
        var configs = mock(PlatformImChannelConfigService.class);
        var config = config(9L, "bot-1");
        when(configs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret", null, null));
        when(configs.findNotify("WECOM")).thenReturn(config);
        var transport = new FakeTransport();
        var factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        var clock = new MutableClock();
        clock.advance(1_799_999_000_000L);
        var queued = new java.util.ArrayList<Runnable>();
        var manager = manager(configs, mock(WecomConnectionStatusStore.class), factory,
                grantingLeaseStore(), 500L, clock, queued::add);
        var router = new WecomInboundRouter();
        var inbound = mock(WecomInboundService.class);
        router.register(inbound);
        manager.setInboundRouter(router);
        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);
        String message = """
                {"cmd":"aibot_msg_callback","body":{"msgid":"m1","chatid":"wr-1","chattype":"group",
                 "from":{"userid":"u1"},"msgtype":"text","text":{"content":"@bot hello"}%s}}
                """;
        transport.listener.onText(message.formatted(""));
        clock.advance(3000L);
        transport.listener.onText(message.formatted(",\"create_time\":1730000000"));
        transport.listener.onText(message.formatted(",\"create_time\":1730000000123"));
        transport.listener.onText(message.formatted(",\"create_time\":\"bad\""));
        queued.forEach(Runnable::run);

        var captured = org.mockito.ArgumentCaptor.forClass(WecomProtocol.Inbound.class);
        verify(inbound, times(4)).handle(any(), captured.capture());
        assertEquals(List.of(1_800_000_000_000L, 1_730_000_000_000L, 1_730_000_000_123L, 0L),
                captured.getAllValues().stream().map(WecomProtocol.Inbound::createdAt).toList());
        manager.stopAll();
    }

    @Test
    void theSocketReaderReturnsBeforeACommandReplyIsAcknowledged() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomInboundService inbound = mock(WecomInboundService.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            Thread.sleep(600L);
            return null;
        }).when(inbound).handle(any(), any());
        WecomInboundRouter router = new WecomInboundRouter();
        router.register(inbound);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            WecomLongConnectionClientManager manager = manager(imConfigs,
                    mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 3000L,
                    new MutableClock(), executor);
            manager.setInboundRouter(router);
            manager.start(config);
            transport.listener.onOpen();
            transport.ack("subscribe", 0);

            String message = "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m1\","
                    + "\"chatid\":\"wr-1\",\"chattype\":\"group\",\"msgtype\":\"text\","
                    + "\"text\":{\"content\":\"@bot 群信息\"}}}";
            long startedAt = System.nanoTime();
            transport.listener.onText(message);
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

            assertTrue(elapsedMillis < 1000L, "reader waited for the reply");
            verify(inbound, timeout(2000)).handle(any(), any());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void inboundFramesBeforeTheSubscriptionIsAcknowledgedAreIgnored() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomInboundService inbound = mock(WecomInboundService.class);
        WecomInboundRouter router = new WecomInboundRouter();
        router.register(inbound);
        WecomLongConnectionClientManager manager = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 30L,
                new MutableClock());
        manager.setInboundRouter(router);
        manager.start(config);

        transport.listener.onText("{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m1\","
                + "\"chatid\":\"wr-1\",\"chattype\":\"group\",\"msgtype\":\"text\","
                + "\"text\":{\"content\":\"@bot 群信息\"}}}");

        verify(inbound, never()).handle(any(), any());
    }

    @Test
    void incompleteConfigsNeverOpenAConnection() {
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        WecomLongConnectionClientManager manager = manager(mock(PlatformImChannelConfigService.class),
                mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 30L,
                new MutableClock());
        PlatformImChannelConfigDO disabled = config(9L, "bot-1");
        disabled.setEnabled(0);

        manager.start(disabled);
        manager.start(null);
        assertFalse(manager.isConnected(null));

        verify(factory, never()).create(anyString());
    }

    @Test
    void missingSecretMarksTheConnectionFailed() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials(" ", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());

        assertThrows(IllegalStateException.class, () -> manager.start(config));

        verify(statusStore).markFailed(any());
        verify(factory, never()).create(anyString());
    }

    @Test
    void transportConnectFailureMarksTheConnectionFailed() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        FakeTransport failing = new FakeTransport();
        failing.failConnect = true;
        when(factory.create(anyString())).thenReturn(failing);
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());

        assertThrows(IllegalStateException.class, () -> manager.start(config));

        verify(statusStore).markFailed(any());
    }

    @Test
    void acknowledgementErrorDropsTheOwnedConnection() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL)).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());
        manager.start(config);

        transport.ack("req", 93000);

        assertFalse(manager.isConnected(9L));
        assertTrue(transport.closed);
        verify(statusStore, atLeastOnce()).markFailed(any());
        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> manager.sendText(9L, "u1", 1, "hello"));
        assertEquals("connectionUnavailable", failure.getCode());
    }

    @Test
    void lateErrorAcknowledgementsDoNotTearDownTheSubscribedConnection() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 30L,
                new MutableClock());
        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);

        transport.ack("expired-request", 93000);

        assertTrue(manager.isConnected(9L));
        assertFalse(transport.closed);
    }

    @Test
    void transportFailureDropsTheConnectionSoStartCanReconnect() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport first = new FakeTransport();
        FakeTransport second = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL))
                .thenReturn(first, second);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());
        manager.start(config);

        first.listener.onFailure(new IllegalStateException("socket lost"));
        assertFalse(manager.isConnected(9L));
        assertTrue(first.closed);

        manager.start(config);
        second.listener.onOpen();
        assertTrue(manager.isConnected(9L));
        assertFalse(second.sent.isEmpty());
    }

    @Test
    void serverCloseRemovesTheConnectionAndReconnectsAfterBackoff() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport first = new FakeTransport();
        FakeTransport second = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(first, second);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        MutableClock clock = new MutableClock();
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, clock);
        manager.start(config);
        first.listener.onOpen();
        first.ack("subscribe", 0);

        first.listener.onClose(1000, "server shutdown");

        assertFalse(manager.isConnected(9L));
        assertTrue(first.closed);
        verify(statusStore, atLeastOnce()).markFailed(any());

        manager.reconcile(config);
        verify(factory, times(1)).create(anyString());

        clock.advance(100L);
        manager.reconcile(config);
        assertTrue(manager.isConnected(9L));
        second.listener.onOpen();
        assertTrue(second.sent.get(0).contains("aibot_subscribe"));
    }

    @Test
    void heartbeatRunsOnTheTickAndAnIdleSocketIsRebuilt() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport first = new FakeTransport();
        FakeTransport second = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(first, second);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        MutableClock clock = new MutableClock();
        WecomLongConnectionClientManager manager = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 30L, clock);
        manager.start(config);
        first.listener.onOpen();
        first.ack("subscribe", 0);

        clock.advance(15L);
        manager.reconcile(config);
        assertTrue(first.sent.stream().anyMatch(frame -> frame.contains("ping")),
                "expected a heartbeat frame");

        clock.advance(100L);
        manager.reconcile(config);
        assertFalse(manager.isConnected(9L));
        assertTrue(first.closed);

        clock.advance(100L);
        manager.reconcile(config);
        assertTrue(manager.isConnected(9L));
    }

    @Test
    void reconcileKeepsTheSameSnapshotAndRestartsAChangedIdentity() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport first = new FakeTransport();
        FakeTransport second = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL))
                .thenReturn(first, second);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());

        manager.reconcile(config);
        manager.reconcile(config);
        verify(factory, times(1)).create(WecomLongConnectionClientManager.DEFAULT_URL);

        PlatformImChannelConfigDO changed = config(9L, "bot-2");
        when(imConfigs.decryptNotifyCredentials(changed)).thenReturn(new ImGroupChatCredentials("secret-2", null, null));
        manager.reconcile(changed);
        assertTrue(first.closed);

        manager.reconcile(null);
        assertTrue(second.closed);
        manager.stop(null);
        manager.stop(config(100L, "bot-9"));
    }

    @Test
    void subscribeSendFailureMarksTheConnectionFailed() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport transport = new FakeTransport();
        transport.failSend = true;
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL)).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());
        manager.start(config);

        transport.listener.onOpen();

        verify(statusStore, atLeastOnce()).markFailed(any());
        assertFalse(manager.isConnected(9L));
    }

    @Test
    void acknowledgementsMayArriveAfterTheSendCallReturns() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomLongConnectionClientManager manager = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, grantingLeaseStore(), 3000L,
                new MutableClock());
        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);

        java.util.concurrent.CompletableFuture<String> result = java.util.concurrent.CompletableFuture
                .supplyAsync(() -> manager.sendText(9L, "u1", 1, "hello"));
        String requestId = null;
        long deadline = System.currentTimeMillis() + 2000L;
        while (System.currentTimeMillis() < deadline) {
            List<String> sent = List.copyOf(transport.sent);
            String last = sent.isEmpty() ? "" : sent.get(sent.size() - 1);
            if (last.contains("hello")) {
                requestId = WecomProtocol.parse(last).path("headers").path("req_id").asText();
                break;
            }
            Thread.sleep(20L);
        }
        assertTrue(requestId != null && !requestId.isBlank());
        transport.ack(requestId, 0);

        assertEquals(requestId, result.get(2, TimeUnit.SECONDS));
    }

    @Test
    void providerErrorCodesAreClassifiedForRetryPolicy() {
        assertNull(WecomLongConnectionClientManager.failureForCode(0));
        assertEquals(WecomDeliveryFailure.Category.RATE_LIMITED,
                WecomLongConnectionClientManager.failureForCode(45009).getCategory());
        assertEquals(WecomDeliveryFailure.Category.AUTH_FAILED,
                WecomLongConnectionClientManager.failureForCode(40001).getCategory());
        assertEquals(WecomDeliveryFailure.Category.TARGET_INVALID,
                WecomLongConnectionClientManager.failureForCode(81013).getCategory());
        assertEquals(WecomDeliveryFailure.Category.PERMANENT,
                WecomLongConnectionClientManager.failureForCode(93000).getCategory());
    }

    @Test
    void aLeaseStoreOutageKeepsTheConnectionButBlocksNewOnes() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomConnectionLeaseStore leaseStore = grantingLeaseStore();
        WecomLongConnectionClientManager manager = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, leaseStore, 30L,
                new MutableClock());
        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);

        org.mockito.Mockito.doThrow(new IllegalStateException("redis down"))
                .when(leaseStore).acquireOrRenew(any(), anyLong());
        manager.reconcile(config);
        assertTrue(manager.isConnected(9L));

        WecomConnectionLeaseStore failing = mock(WecomConnectionLeaseStore.class);
        when(failing.acquireOrRenew(any(), anyLong()))
                .thenThrow(new IllegalStateException("redis down"));
        WecomSocketTransportFactory blockedFactory = mock(WecomSocketTransportFactory.class);
        WecomLongConnectionClientManager blocked = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), blockedFactory, failing, 30L,
                new MutableClock());
        blocked.reconcile(config);
        verify(blockedFactory, never()).create(anyString());
    }

    @Test
    void losingTheFencingTokenStopsSendingOnThisInstance() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(anyString())).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        WecomConnectionLeaseStore leaseStore = grantingLeaseStore();
        WecomLongConnectionClientManager manager = manager(imConfigs,
                mock(WecomConnectionStatusStore.class), factory, leaseStore, 30L,
                new MutableClock());
        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);
        when(leaseStore.isCurrent(any())).thenReturn(false);

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> manager.sendText(9L, "u1", 1, "hello"));

        assertEquals("connectionUnavailable", failure.getCode());
        assertFalse(manager.isConnected(9L));
        assertTrue(transport.closed);
    }

    @Test
    void inboundExecutorShutdownToleratesPlainExecutors() {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        WecomLongConnectionClientManager manager = manager(mock(PlatformImChannelConfigService.class),
                mock(WecomConnectionStatusStore.class), mock(WecomSocketTransportFactory.class),
                grantingLeaseStore(), 30L, new MutableClock(), executor);
        manager.shutdownInboundExecutor();
        assertTrue(executor.isShutdown());

        WecomLongConnectionClientManager direct = manager(mock(PlatformImChannelConfigService.class),
                mock(WecomConnectionStatusStore.class), mock(WecomSocketTransportFactory.class),
                grantingLeaseStore(), 30L, new MutableClock());
        direct.shutdownInboundExecutor();
    }

    @Test
    void missingCredentialsMarkTheConnectionFailedBeforeConnecting() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(null);
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 30L, new MutableClock());

        assertThrows(IllegalStateException.class, () -> manager.start(config));

        verify(statusStore).markFailed(any());
        verify(factory, never()).create(anyString());
    }

    @Test
    void unsupportedAndDirectInboundFramesAreLoggedAndGatedByTheStoredConfig() throws Exception {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore statusStore = mock(WecomConnectionStatusStore.class);
        FakeTransport transport = new FakeTransport();
        WecomSocketTransportFactory factory = mock(WecomSocketTransportFactory.class);
        when(factory.create(WecomLongConnectionClientManager.DEFAULT_URL)).thenReturn(transport);
        PlatformImChannelConfigDO config = config(9L, "bot-1");
        when(imConfigs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret-1", null, null));
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomInboundService inbound = mock(WecomInboundService.class);
        WecomInboundRouter router = new WecomInboundRouter();
        router.register(inbound);
        WecomLongConnectionClientManager manager = manager(imConfigs, statusStore, factory,
                grantingLeaseStore(), 100L, new MutableClock());
        manager.setInboundRouter(router);
        manager.start(config);
        transport.listener.onOpen();
        transport.ack("subscribe", 0);

        transport.listener.onText("not-json");
        transport.listener.onText("{\"cmd\":\"other\"}");
        transport.listener.onText("{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgtype\":\"image\"}}");
        transport.listener.onText("{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m2\","
                + "\"chattype\":\"single\",\"msgtype\":\"text\",\"from\":{\"userid\":\"u1\"},"
                + "\"text\":{\"content\":\"hello\"}}}");
        transport.listener.onText("{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m3\","
                + "\"chatid\":\"chat-x\",\"chattype\":\"other\",\"msgtype\":\"text\","
                + "\"text\":{}}}");
        verify(inbound, times(2)).handle(any(), any());

        config.setEnabled(0);
        transport.listener.onText("{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m2\","
                + "\"chattype\":\"single\",\"msgtype\":\"text\",\"from\":{\"userid\":\"u1\"},"
                + "\"text\":{\"content\":\"hello\"}}}");
        verify(inbound, times(2)).handle(any(), any());
        manager.stopAll();
    }

    private static final class FakeTransport implements WecomSocketTransport {
        private Listener listener;
        private final List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        private boolean closed;
        private volatile boolean autoAck;
        private volatile boolean failConnect;
        private volatile boolean failSend;

        @Override
        public void connect(Listener listener) throws Exception {
            if (failConnect) {
                throw new IllegalStateException("connect failed");
            }
            this.listener = listener;
        }

        @Override
        public void send(String frame) throws Exception {
            if (failSend) {
                throw new IllegalStateException("send failed");
            }
            sent.add(frame);
            if (autoAck) {
                String requestId = WecomProtocol.parse(frame).path("headers").path("req_id").asText();
                ack(requestId, 0);
            }
        }

        void ack(String requestId, int code) {
            listener.onText("{\"errcode\":" + code + ",\"headers\":{\"req_id\":\""
                    + requestId + "\"}}");
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    static final class MutableClock extends Clock {
        private long millis = 1_000_000L;

        void advance(long deltaMillis) {
            millis += deltaMillis;
        }

        @Override
        public long millis() {
            return millis;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
