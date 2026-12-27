package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.ImEffectiveChannelConfig;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FeishuMultiApplicationManagerTest {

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

    @Test
    void splitApplicationsConnectSeparatelyAndDedupeByApplication() {
        when(factory.create(any(), anyString(), any(), any(), any())).thenReturn(client);

        manager.reconcileApplications(List.of(
                application("cli_group", "group-secret", 20L, "GROUP_CHAT"),
                application("cli_notify", "notify-secret", 10L, "NOTIFY")));

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(factory, times(2)).create(captor.capture(), anyString(), any(), any(), any());
        assertTrue(captor.getAllValues().stream()
                .anyMatch(config -> "cli_group".equals(config.getAppKey())));
        assertTrue(captor.getAllValues().stream()
                .anyMatch(config -> "cli_notify".equals(config.getAppKey())));
        verify(statusStore, times(2)).markConnected(any());
    }

    @Test
    void identicalApplicationWithBothPurposesConnectsOnce() {
        when(factory.create(any(), anyString(), any(), any(), any())).thenReturn(client);

        manager.reconcileApplications(List.of(
                application("cli_same", "secret", 20L, "GROUP_CHAT"),
                application("cli_same", "secret", 10L, "NOTIFY")));

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(factory, times(1)).create(captor.capture(), anyString(), any(), any(), any());
        assertEquals("cli_same", captor.getValue().getAppKey());
    }

    @Test
    void notificationOnlyApplicationIgnoresGroupEvents() {
        manager.dispatchApplication(
                application("cli_notify", "secret", 10L, "NOTIFY"),
                groupEvent("cli_notify"));

        verify(imConfigs, never()).resolveEffective(anyString());
        verifyNoInteractions(inbox);
    }

    @Test
    void groupEventsRecheckTheEffectiveIdentityBeforeDispatch() throws Exception {
        PlatformImChannelConfigDO group = row(20L, "cli_group");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(effective("cli_group"));
        when(imConfigs.findGroupChatById(20L)).thenReturn(group);

        manager.dispatchApplication(
                application("cli_group", "secret", 20L, "GROUP_CHAT"),
                groupEvent("cli_group"));

        verify(inbox).acceptShared(eq(group), any(JsonNode.class));
    }

    @Test
    void lateEventsAfterAnIdentityChangeAreIgnored() throws Exception {
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(effective("cli_new"));

        manager.dispatchApplication(
                application("cli_old", "secret", 20L, "GROUP_CHAT"),
                groupEvent("cli_old"));

        verifyNoInteractions(inbox);
    }

    @Test
    void failedHandshakeNeverReportsConnected() {
        when(factory.create(any(), anyString(), any(), any(), any()))
                .thenThrow(new IllegalStateException("handshake failed"));

        assertThrows(IllegalStateException.class, () -> manager.reconcileApplications(List.of(
                application("cli_group", "secret", 20L, "GROUP_CHAT"))));

        verify(statusStore).markFailed(any());
        verify(statusStore, never()).markConnected(any());
    }

    @Test
    void rotatedCredentialsRestartAndStaleApplicationsStop() {
        when(factory.create(any(), anyString(), any(), any(), any())).thenReturn(client);

        manager.reconcileApplications(List.of(application("cli_a", "secret", 1L, "GROUP_CHAT")));
        manager.reconcileApplications(List.of(new FeishuLongConnectionClientManager.EffectiveApplication(
                "cli_a", "secret", 1L, "kms://rotated", Set.of("GROUP_CHAT"))));
        manager.reconcileApplications(List.of(application("cli_b", "secret", 2L, "GROUP_CHAT")));

        verify(factory, times(3)).create(any(), anyString(), any(), any(), any());
        verify(client, org.mockito.Mockito.atLeastOnce()).close();
    }

    @Test
    void conflictingSecretsForOneApplicationKeepTheFirstDesiredConnection() {
        when(factory.create(any(), anyString(), any(), any(), any())).thenReturn(client);

        manager.reconcileApplications(List.of(
                new FeishuLongConnectionClientManager.EffectiveApplication(
                        "cli_same", "first", 1L, "kms://1", Set.of("GROUP_CHAT")),
                new FeishuLongConnectionClientManager.EffectiveApplication(
                        "cli_same", "second", 2L, "kms://2", Set.of("NOTIFY"))));

        verify(factory, times(1)).create(any(), anyString(), any(), any(), any());
    }

    @Test
    void dispatchIgnoresMalformedAndUnrelatedEvents() {
        manager.dispatchApplication(application("cli_group", "secret", 20L, "GROUP_CHAT"),
                "{not-json".getBytes(StandardCharsets.UTF_8));
        manager.dispatchApplication(application("cli_group", "secret", 20L, "GROUP_CHAT"),
                groupEvent("cli_other"));
        manager.dispatchApplication(application("cli_group", "secret", 20L, "GROUP_CHAT"),
                p2pEvent("cli_group"));
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(null);
        manager.dispatchApplication(application("cli_group", "secret", 20L, "GROUP_CHAT"),
                groupEvent("cli_group"));

        verifyNoInteractions(inbox);
    }

    @Test
    void dispatchStopsWhenTheChannelModeOrIdentityNoLongerMatches() {
        FeishuLongConnectionClientManager.EffectiveApplication application =
                application("cli_group", "secret", 20L, "GROUP_CHAT");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(effective("cli_group", true, "HTTP"));
        manager.dispatchApplication(application, groupEvent("cli_group"));

        when(imConfigs.resolveEffective("FEISHU")).thenReturn(effective("cli_group", false, "LONG_CONNECTION"));
        manager.dispatchApplication(application, groupEvent("cli_group"));

        when(imConfigs.resolveEffective("FEISHU")).thenReturn(effective("cli_other", true, "LONG_CONNECTION"));
        manager.dispatchApplication(application, groupEvent("cli_group"));

        when(imConfigs.resolveEffective("FEISHU")).thenReturn(effective("cli_group", true, "LONG_CONNECTION"));
        when(imConfigs.findGroupChatById(20L)).thenReturn(null);
        manager.dispatchApplication(application, groupEvent("cli_group"));

        verifyNoInteractions(inbox);
    }

    @Test
    void unchangedApplicationsDoNotRestartAndNullOrBlankEntriesAreIgnored() {
        when(factory.create(any(), anyString(), any(), any(), any())).thenReturn(client);
        FeishuLongConnectionClientManager.EffectiveApplication application =
                application("cli_a", "secret", 1L, "GROUP_CHAT");

        manager.reconcileApplications(List.of(application));
        manager.reconcileApplications(List.of(application));
        manager.reconcileApplications(java.util.Arrays.asList(
                null,
                new FeishuLongConnectionClientManager.EffectiveApplication(
                        "", "secret", 2L, "kms://2", Set.of("GROUP_CHAT")),
                new FeishuLongConnectionClientManager.EffectiveApplication(
                        "cli_blank", " ", 3L, "kms://3", Set.of("GROUP_CHAT"))));
        manager.reconcileApplications(null);

        verify(factory, times(1)).create(any(), anyString(), any(), any(), any());
        verify(client, times(1)).close();
    }

    @Test
    void dispatchIgnoresMissingPurposesAndOtherEventTypes() {
        manager.dispatchApplication(null, groupEvent("cli_a"));
        manager.dispatchApplication(new FeishuLongConnectionClientManager.EffectiveApplication(
                "cli_a", "secret", 1L, "kms://1", null), groupEvent("cli_a"));
        String otherEvent = "{\"header\":{\"app_id\":\"cli_group\","
                + "\"event_type\":\"im.chat.member.bot.added_v1\"},"
                + "\"event\":{\"message\":{\"chat_type\":\"group\"}}}";
        manager.dispatchApplication(application("cli_group", "secret", 20L, "GROUP_CHAT"),
                otherEvent.getBytes(StandardCharsets.UTF_8));

        verifyNoInteractions(inbox);
    }

    @Test
    void dispatchIgnoresAStoredRowWithAnotherIdentity() {
        PlatformImChannelConfigDO row = row(20L, "cli_other");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(effective("cli_group"));
        when(imConfigs.findGroupChatById(20L)).thenReturn(row);

        manager.dispatchApplication(application("cli_group", "secret", 20L, "GROUP_CHAT"),
                groupEvent("cli_group"));

        verifyNoInteractions(inbox);
    }

    private static ImEffectiveChannelConfig effective(String groupAppKey, boolean enabled,
            String subscription) {
        ImEffectiveChannelConfig.EffectiveBot group = new ImEffectiveChannelConfig.EffectiveBot(
                "GROUP_CHAT", 20L, groupAppKey, null, null, enabled, enabled, "secret",
                null, null, "kms://20", 1, 0);
        return new ImEffectiveChannelConfig("FEISHU", "SPLIT", subscription, 1,
                false, null, null, group);
    }

    private static byte[] p2pEvent(String appId) {
        String body = "{\"header\":{\"app_id\":\"" + appId
                + "\",\"event_type\":\"im.message.receive_v1\"},"
                + "\"event\":{\"message\":{\"chat_type\":\"p2p\",\"message_type\":\"text\"}}}";
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private static FeishuLongConnectionClientManager.EffectiveApplication application(
            String appKey, String secret, Long configId, String purpose) {
        return new FeishuLongConnectionClientManager.EffectiveApplication(appKey, secret,
                configId, "kms://" + configId, Set.of(purpose));
    }

    private static ImEffectiveChannelConfig effective(String groupAppKey) {
        ImEffectiveChannelConfig.EffectiveBot group = new ImEffectiveChannelConfig.EffectiveBot(
                "GROUP_CHAT", 20L, groupAppKey, null, null, true, true, "secret",
                null, null, "kms://20", 1, 0);
        return new ImEffectiveChannelConfig("FEISHU", "SPLIT", "LONG_CONNECTION", 1,
                false, null, null, group);
    }

    private static PlatformImChannelConfigDO row(Long id, String appKey) {
        PlatformImChannelConfigDO row = new PlatformImChannelConfigDO();
        row.setId(id);
        row.setProvider("FEISHU");
        row.setPurpose("GROUP_CHAT");
        row.setAppKey(appKey);
        row.setEnabled(1);
        row.setSubscriptionMode("LONG_CONNECTION");
        row.setCredentialRef("kms://20");
        row.setVersion(1);
        return row;
    }

    private static byte[] groupEvent(String appId) {
        String body = "{\"header\":{\"app_id\":\"" + appId
                + "\",\"event_type\":\"im.message.receive_v1\"},"
                + "\"event\":{\"message\":{\"chat_type\":\"group\",\"message_type\":\"text\","
                + "\"content\":\"{\\\"text\\\":\\\"hello\\\"}\"}}}";
        return body.getBytes(StandardCharsets.UTF_8);
    }
}