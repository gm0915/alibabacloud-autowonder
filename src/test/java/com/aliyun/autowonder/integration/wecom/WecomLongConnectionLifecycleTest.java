package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomLongConnectionLifecycleTest {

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
    void reconcilesOnlyWhenWecomIsTheSelectedChannel() {
        WecomLongConnectionClientManager manager = mock(WecomLongConnectionClientManager.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        PlatformImChannelConfigDO config = config();
        when(imConfigs.selectedProvider()).thenReturn("WECOM");
        when(imConfigs.findNotify("WECOM")).thenReturn(config);
        WecomLongConnectionLifecycle lifecycle =
                new WecomLongConnectionLifecycle(manager, imConfigs, true);

        lifecycle.start();

        assertTrue(lifecycle.isRunning());
        verify(manager).reconcile(config);

        lifecycle.stop();
        verify(manager).stopAll();
    }

    @Test
    void disabledLifecycleAndOtherChannelsDoNothing() {
        WecomLongConnectionClientManager manager = mock(WecomLongConnectionClientManager.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionLifecycle disabled =
                new WecomLongConnectionLifecycle(manager, imConfigs, false);

        disabled.start();
        disabled.reconcile();
        verify(manager, never()).reconcile(org.mockito.ArgumentMatchers.any());

        WecomLongConnectionLifecycle enabled =
                new WecomLongConnectionLifecycle(manager, imConfigs, true);
        when(imConfigs.selectedProvider()).thenReturn("DINGTALK");
        enabled.start();
        verify(manager).reconcile(null);
    }

    @Test
    void reconciliationFailuresAreSwallowed() {
        WecomLongConnectionClientManager manager = mock(WecomLongConnectionClientManager.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        when(imConfigs.selectedProvider()).thenReturn("WECOM");
        when(imConfigs.findNotify("WECOM")).thenThrow(new IllegalStateException("db down"));
        WecomLongConnectionLifecycle lifecycle =
                new WecomLongConnectionLifecycle(manager, imConfigs, true);

        lifecycle.start();

        verify(manager).reconcile(null);
    }

    @Test
    void managerOnlyConstructorStopsEverythingWhenNoConfigSourceExists() {
        WecomLongConnectionClientManager manager = mock(WecomLongConnectionClientManager.class);
        WecomLongConnectionLifecycle lifecycle = new WecomLongConnectionLifecycle(manager);

        lifecycle.start();

        verify(manager).reconcile(null);
        lifecycle.stop();
        verify(manager).stopAll();
    }

    @Test
    void reconcileBeforeStartDoesNothing() {
        WecomLongConnectionClientManager manager = mock(WecomLongConnectionClientManager.class);
        WecomLongConnectionLifecycle lifecycle =
                new WecomLongConnectionLifecycle(manager, mock(PlatformImChannelConfigService.class), true);

        lifecycle.reconcile();

        verify(manager, never()).reconcile(org.mockito.ArgumentMatchers.any());
    }
}
