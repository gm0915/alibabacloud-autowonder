package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.ImGroupChatCredentials;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FeishuLongConnectionClientManagerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PlatformImChannelConfigService imConfigs =
            mock(PlatformImChannelConfigService.class);
    private final FeishuInbox inbox = mock(FeishuInbox.class);
    private final FeishuBindingService bindings = mock(FeishuBindingService.class);
    private final FeishuApiClient api = mock(FeishuApiClient.class);
    private final ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
    private final FeishuLongConnectionStatusStore statusStore =
            mock(FeishuLongConnectionStatusStore.class);
    private final FeishuLongConnectionProperties properties = new FeishuLongConnectionProperties();
    private final FeishuLongConnectionClientFactory factory =
            mock(FeishuLongConnectionClientFactory.class);
    private final FeishuLongConnectionClient client = mock(FeishuLongConnectionClient.class);
    private final FeishuLongConnectionClientManager manager = new FeishuLongConnectionClientManager(
            imConfigs, inbox, bindings, api, admission, JSON, statusStore, properties, factory);

    FeishuLongConnectionClientManagerTest() {
        doAnswer(invocation -> new ImGroupChatCredentials("secret", null, null))
                .when(imConfigs).decryptGroupChatCredentials(any());
        when(factory.create(any(), anyString(), any(), any(), any())).thenReturn(client);
    }

    @Test
    void skipsHttpModeAndIncompleteConfigs() {
        PlatformImChannelConfigDO http = config(50L, "cli_shared");
        http.setSubscriptionMode("HTTP");

        manager.start(http);

        verifyNoInteractions(factory);
        assertEquals(false, FeishuLongConnectionClientManager.isEnabledLongConnection(http));

        PlatformImChannelConfigDO noSecret = config(50L, "cli_shared");
        noSecret.setCredentialRef(null);
        assertEquals(false, FeishuLongConnectionClientManager.isEnabledLongConnection(noSecret));
    }

    @Test
    void missingSharedSecretFailsTheConnectionWithSanitizedStatus() {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        when(imConfigs.decryptGroupChatCredentials(config)).thenReturn(null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> manager.start(config));

        assertTrue(error.getMessage().contains("50"));
        verify(statusStore).markConnecting(config);
        verify(statusStore).markFailed(config);
        verify(factory, never()).create(any(), anyString(), any(), any(), any());
    }

    @Test
    void connectsOnceAndSkipsAnUnchangedSnapshot() {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");

        manager.start(config);
        manager.start(config);

        verify(factory, times(1)).create(eq(config), eq("secret"), any(), any(), any());
        verify(statusStore).markConnecting(config);
        verify(statusStore).markConnected(config);
        verify(client, never()).close();
    }

    @Test
    void restartsWhenTheStoredCredentialBundleChanges() {
        PlatformImChannelConfigDO first = config(50L, "cli_shared");
        manager.start(first);

        PlatformImChannelConfigDO updated = config(50L, "cli_shared");
        updated.setCredentialRef("kms://rotated");
        manager.start(updated);

        verify(factory, times(2)).create(any(), anyString(), any(), any(), any());
        verify(statusStore, times(2)).markConnecting(any());
        verify(statusStore, times(2)).markConnected(any());
        verify(statusStore).markNotConnected(any());
        verify(client).close();
    }

    @Test
    void reconnectingHookMarksConnecting() {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        manager.start(config);

        ArgumentCaptor<Runnable> onReconnecting = ArgumentCaptor.forClass(Runnable.class);
        ArgumentCaptor<Runnable> onReconnected = ArgumentCaptor.forClass(Runnable.class);
        verify(factory).create(any(), anyString(), any(), onReconnecting.capture(),
                onReconnected.capture());
        onReconnecting.getValue().run();
        onReconnected.getValue().run();

        verify(statusStore, times(2)).markConnecting(config);
        verify(statusStore, times(2)).markConnected(config);
    }

    @Test
    void reconcileStopsEverythingWhenTheChannelNoLongerWantsAConnection() {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        manager.start(config);

        manager.reconcile(null);

        verify(statusStore, times(1)).markNotConnected(any());
        manager.reconcile(null);
        verify(statusStore, times(1)).markNotConnected(any());
    }

    @Test
    void reconcileStopsAStaleApplicationKey() {
        manager.start(config(50L, "cli_old"));

        manager.reconcile(config(51L, "cli_new"));

        verify(factory, times(2)).create(any(), anyString(), any(), any(), any());
        verify(statusStore, times(1)).markNotConnected(any());
    }

    @Test
    void stopIgnoresAConnectionOwnedByAnotherConfig() {
        manager.start(config(50L, "cli_shared"));
        PlatformImChannelConfigDO other = config(51L, "cli_shared");

        manager.stop(other);
        manager.stop(null);

        verify(statusStore, never()).markNotConnected(any());
    }

    @Test
    void stopReleasesTheConnection() {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        manager.start(config);

        manager.stop(config);

        verify(statusStore).markNotConnected(any());
    }

    @Test
    void dispatchDeliversAdmittedGroupMessagesFromTheCurrentConfig() throws Exception {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        when(imConfigs.findGroupChatById(50L)).thenReturn(config);

        manager.dispatch(50L, "cli_shared", JSON.writeValueAsBytes(groupEvent("hello")));

        ArgumentCaptor<JsonNode> payload = ArgumentCaptor.forClass(JsonNode.class);
        verify(inbox).acceptShared(eq(config), payload.capture());
        assertEquals("om_group", payload.getValue().path("message").path("message_id").asText());
    }

    @Test
    void dispatchIgnoresConfigsSwitchedBackToHttp() throws Exception {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        config.setSubscriptionMode("HTTP");
        when(imConfigs.findGroupChatById(50L)).thenReturn(config);

        manager.dispatch(50L, "cli_shared", JSON.writeValueAsBytes(groupEvent("hello")));

        verifyNoInteractions(inbox);
    }

    @Test
    void dispatchIgnoresApplicationOrEventTypeMismatches() throws Exception {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        when(imConfigs.findGroupChatById(50L)).thenReturn(config);

        manager.dispatch(50L, "cli_other", JSON.writeValueAsBytes(groupEvent("hello")));
        JsonNode wrongEvent = groupEvent("hello");
        ((com.fasterxml.jackson.databind.node.ObjectNode) wrongEvent.path("header"))
                .put("event_type", "im.chat.member.bot.added_v1");
        manager.dispatch(50L, "cli_shared", JSON.writeValueAsBytes(wrongEvent));

        verifyNoInteractions(inbox);
    }

    @Test
    void dispatchIgnoresMalformedPayloadsAndPrivateChats() throws Exception {
        PlatformImChannelConfigDO config = config(50L, "cli_shared");
        when(imConfigs.findGroupChatById(50L)).thenReturn(config);

        manager.dispatch(50L, "cli_shared", "not-json".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        manager.dispatch(50L, "cli_shared", JSON.writeValueAsBytes(groupEvent("hello", "p2p")));

        verifyNoInteractions(inbox);
    }

    @Test
    void dispatchKeepsConfigReadFailuresRetryable() {
        when(imConfigs.findGroupChatById(50L)).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class,
                () -> manager.dispatch(50L, "cli_shared", new byte[0]));
    }

    private PlatformImChannelConfigDO config(Long id, String appKey) {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(id);
        config.setProvider("FEISHU");
        config.setPurpose("GROUP_CHAT");
        config.setSubscriptionMode("LONG_CONNECTION");
        config.setEnabled(1);
        config.setAppKey(appKey);
        config.setCredentialRef("kms://bundle");
        return config;
    }

    private static JsonNode groupEvent(String text) throws Exception {
        return groupEvent(text, "group");
    }

    private static JsonNode groupEvent(String text, String chatType) throws Exception {
        var root = JSON.createObjectNode();
        var header = root.putObject("header");
        header.put("app_id", "cli_shared");
        header.put("event_type", "im.message.receive_v1");
        var event = root.putObject("event");
        event.putObject("sender").put("sender_type", "user");
        var message = event.putObject("message");
        message.put("chat_type", chatType);
        message.put("chat_id", "oc_group");
        message.put("message_id", "om_group");
        message.put("message_type", "text");
        message.put("content", JSON.writeValueAsString(Map.of("text", text)));
        message.putArray("mentions");
        return root;
    }
}