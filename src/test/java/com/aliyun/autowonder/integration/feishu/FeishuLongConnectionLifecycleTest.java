package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.ImEffectiveChannelConfig;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FeishuLongConnectionLifecycleTest {

    private final FeishuLongConnectionProperties properties = new FeishuLongConnectionProperties();
    private final FeishuLongConnectionClientManager manager =
            mock(FeishuLongConnectionClientManager.class);
    private final PlatformImChannelConfigService imConfigs =
            mock(PlatformImChannelConfigService.class);

    @Test
    void disabledPropertiesSkipStartupReconciliation() {
        properties.setEnabled(false);
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        assertTrue(lifecycle.isRunning());
        verifyNoInteractions(manager, imConfigs);
    }

    @Test
    void startReconcilesTheEffectiveFeishuApplications() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(splitEffective(
                bot("NOTIFY", 10L, "cli_notify", "notify-secret"),
                bot("GROUP_CHAT", 20L, "cli_group", "group-secret")));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        ArgumentCaptor<List<FeishuLongConnectionClientManager.EffectiveApplication>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(manager).reconcileApplications(captor.capture());
        assertEquals(2, captor.getValue().size());
        assertEquals(Set.of("GROUP_CHAT"), captor.getValue().get(0).purposes());
        assertEquals(Set.of("NOTIFY"), captor.getValue().get(1).purposes());
    }

    @Test
    void sameIdentityInSplitModeSharesOneConnection() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(splitEffective(
                bot("NOTIFY", 10L, "cli_same", "secret"),
                bot("GROUP_CHAT", 20L, "cli_same", "secret")));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        ArgumentCaptor<List<FeishuLongConnectionClientManager.EffectiveApplication>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(manager).reconcileApplications(captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals(Set.of("NOTIFY", "GROUP_CHAT"), captor.getValue().get(0).purposes());
    }

    @Test
    void combinedModeConnectsOnceWithBothPurposes() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        ImEffectiveChannelConfig.EffectiveBot unified = bot("UNIFIED", 20L, "cli_one", "secret");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(new ImEffectiveChannelConfig(
                "FEISHU", "COMBINED", "LONG_CONNECTION", 2, false, unified, null, unified));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        ArgumentCaptor<List<FeishuLongConnectionClientManager.EffectiveApplication>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(manager).reconcileApplications(captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals(Set.of("NOTIFY", "GROUP_CHAT"), captor.getValue().get(0).purposes());
    }

    @Test
    void httpModeStopsEveryPersistentConnection() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(new ImEffectiveChannelConfig(
                "FEISHU", "SPLIT", "HTTP", 1, false, null,
                bot("NOTIFY", 10L, "cli_notify", "s"), bot("GROUP_CHAT", 20L, "cli_group", "s")));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        verify(manager).reconcileApplications(List.of());
    }

    @Test
    void otherSelectedChannelsStopTheConnection() {
        when(imConfigs.selectedProvider()).thenReturn("DINGTALK");
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        verify(manager).reconcileApplications(List.of());
    }

    @Test
    void readAndReconcileFailuresNeverBreakTheScheduler() {
        when(imConfigs.selectedProvider()).thenThrow(new IllegalStateException("db down"));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);
        lifecycle.start();

        verify(manager).reconcileApplications(List.of());

        org.mockito.Mockito.doReturn("FEISHU").when(imConfigs).selectedProvider();
        org.mockito.Mockito.doReturn(splitEffective(
                        bot("NOTIFY", 10L, "cli_notify", "s"),
                        bot("GROUP_CHAT", 20L, "cli_group", "s")))
                .when(imConfigs).resolveEffective("FEISHU");
        doThrow(new IllegalStateException("start failed"))
                .when(manager).reconcileApplications(any());
        lifecycle.reconcile();
    }

    @Test
    void scheduledReconcileDoesNothingBeforeStartOrWithoutConfigService() {
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.reconcile();
        verifyNoInteractions(manager);

        FeishuLongConnectionLifecycle withoutService =
                new FeishuLongConnectionLifecycle(properties, manager, null);
        withoutService.start();
        verify(manager).reconcileApplications(List.of());
    }

    @Test
    void stopReleasesConnections() {
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);
        lifecycle.start();
        verify(manager).reconcileApplications(List.of());
        clearInvocations(manager);

        lifecycle.stop();

        assertFalse(lifecycle.isRunning());
        verify(manager).stopAll();
        verify(manager, never()).reconcileApplications(any());
    }

    @Test
    void groupOnlyAndBlankCredentialsDoNotCreateExtraConnections() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(splitEffective(
                null, bot("GROUP_CHAT", 20L, "cli_group", "secret")));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        ArgumentCaptor<List<FeishuLongConnectionClientManager.EffectiveApplication>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(manager).reconcileApplications(captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals(Set.of("GROUP_CHAT"), captor.getValue().get(0).purposes());

        when(imConfigs.resolveEffective("FEISHU")).thenReturn(splitEffective(
                bot("NOTIFY", 10L, "cli_notify", " "),
                bot("GROUP_CHAT", 20L, " ", "secret")));
        lifecycle.reconcile();
        verify(manager).reconcileApplications(List.of());
    }

    private static ImEffectiveChannelConfig splitEffective(
            ImEffectiveChannelConfig.EffectiveBot notify,
            ImEffectiveChannelConfig.EffectiveBot group) {
        return new ImEffectiveChannelConfig("FEISHU", "SPLIT", "LONG_CONNECTION", 1,
                false, null, notify, group);
    }

    @Test
    void notificationOnlySplitModeConnectsTheNotifyApplication() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        ImEffectiveChannelConfig.EffectiveBot notify =
                bot("NOTIFY", 10L, "cli_notify", "secret");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(new ImEffectiveChannelConfig(
                "FEISHU", "SPLIT", "LONG_CONNECTION", 1, false, null, notify, null));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        ArgumentCaptor<List<FeishuLongConnectionClientManager.EffectiveApplication>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(manager).reconcileApplications(captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals(Set.of("NOTIFY"), captor.getValue().get(0).purposes());
    }

    @Test
    void sameIdentityWithDifferentSecretsKeepsOnlyTheGroupConnection() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(splitEffective(
                bot("NOTIFY", 10L, "cli_same", "notify-secret"),
                bot("GROUP_CHAT", 20L, "cli_same", "group-secret")));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        ArgumentCaptor<List<FeishuLongConnectionClientManager.EffectiveApplication>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(manager).reconcileApplications(captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals(Set.of("GROUP_CHAT"), captor.getValue().get(0).purposes());
    }

    @Test
    void disabledOrIncompleteBotsStopEveryConnection() {
        when(imConfigs.selectedProvider()).thenReturn("FEISHU");
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(splitEffective(
                bot("NOTIFY", 10L, "cli_notify", "secret", false, false),
                bot("GROUP_CHAT", 20L, "cli_group", "secret", false, false)));
        FeishuLongConnectionLifecycle lifecycle =
                new FeishuLongConnectionLifecycle(properties, manager, imConfigs);

        lifecycle.start();

        verify(manager).reconcileApplications(List.of());

        ImEffectiveChannelConfig.EffectiveBot unified =
                bot("UNIFIED", 20L, "cli_one", "secret", true, false);
        when(imConfigs.resolveEffective("FEISHU")).thenReturn(new ImEffectiveChannelConfig(
                "FEISHU", "COMBINED", "LONG_CONNECTION", 2, false, unified, null, unified));
        lifecycle.reconcile();
        verify(manager, org.mockito.Mockito.times(2)).reconcileApplications(List.of());
    }

    private static ImEffectiveChannelConfig.EffectiveBot bot(String purpose, Long configId,
            String appKey, String secret) {
        return bot(purpose, configId, appKey, secret, true, true);
    }

    private static ImEffectiveChannelConfig.EffectiveBot bot(String purpose, Long configId,
            String appKey, String secret, boolean enabled, boolean ready) {
        return new ImEffectiveChannelConfig.EffectiveBot(purpose, configId, appKey, null,
                null, enabled, ready, secret, null, null, "kms://" + configId, 1, 0);
    }
}