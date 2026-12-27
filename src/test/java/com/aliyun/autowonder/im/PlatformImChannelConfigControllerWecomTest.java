package com.aliyun.autowonder.im;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.im.dto.ImBotConfigVO;
import com.aliyun.autowonder.im.dto.ImChannelConfigVO;
import com.aliyun.autowonder.im.dto.PlatformImChannelConfigVO;
import com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest;
import com.aliyun.autowonder.integration.feishu.FeishuLongConnectionStatusStore;
import com.aliyun.autowonder.integration.wecom.WecomConnectionStatusStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlatformImChannelConfigControllerWecomTest {

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    private static PlatformImChannelConfigVO channel(String provider, boolean enabled,
                                                     String appKey) {
        PlatformImChannelConfigVO vo = new PlatformImChannelConfigVO();
        vo.setProvider(provider);
        vo.setPurpose("NOTIFY");
        vo.setEnabled(enabled);
        vo.setAppKey(appKey);
        vo.setSecretConfigured(true);
        return vo;
    }

    private static PlatformImChannelConfigDO stored() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setPurpose("NOTIFY");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        return config;
    }

    private static PlatformImChannelConfigController controller(
            PlatformImChannelConfigService configService,
            WecomConnectionStatusStore wecomStore) {
        return new PlatformImChannelConfigController(configService, mock(SystemAdminService.class),
                mock(ImChannelRuntimeStatusService.class),
                mock(FeishuLongConnectionStatusStore.class), wecomStore);
    }

    @Test
    void callbackIgnoresAnyPreviousSocketState() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore store = mock(WecomConnectionStatusStore.class);
        ImChannelConfigVO view = new ImChannelConfigVO();
        view.setProvider("WECOM");
        view.setSubscriptionMode("HTTP");
        ImBotConfigVO bot = new ImBotConfigVO();
        bot.setConfigId(9L);
        bot.setEnabled(true);
        view.setUnified(bot);
        when(configService.configuration("WECOM")).thenReturn(view);
        when(configService.findNotify("WECOM")).thenReturn(stored());
        AutoWonderContext.get().setUserId(100L);

        var result = controller(configService, store).configuration("WECOM").getData();

        assertEquals("NOT_APPLICABLE", result.getUnified().getConnectionStatus());
        verifyNoInteractions(store);
    }

    @Test
    void listAnnotatesOnlyWecomRowsWithTheConnectionState() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore wecomStore = mock(WecomConnectionStatusStore.class);
        when(configService.list(100L)).thenReturn(List.of(
                channel("WECOM", true, "bot-1"), channel("DINGTALK", true, "ding")));
        when(configService.findNotify("WECOM")).thenReturn(stored());
        when(wecomStore.get(9L)).thenReturn(WecomConnectionStatusStore.Status.CONNECTED);
        AutoWonderContext.get().setUserId(100L);

        Result<List<PlatformImChannelConfigVO>> result = controller(configService, wecomStore).list();

        assertEquals("CONNECTED", result.getData().get(0).getConnectionStatus());
        assertEquals("NOT_APPLICABLE", result.getData().get(1).getConnectionStatus());
    }

    @Test
    void getReportsNotConfiguredBeforeTheBotIsSaved() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        when(configService.list(100L)).thenReturn(List.of());
        AutoWonderContext.get().setUserId(100L);

        PlatformImChannelConfigVO view = controller(configService,
                mock(WecomConnectionStatusStore.class)).wecom().getData();

        assertEquals("WECOM", view.getProvider());
        assertEquals("NOT_CONFIGURED", view.getConnectionStatus());
        assertTrue(view.isSelected());
    }

    @Test
    void putSavesThroughTheWecomEndpointAsPlatformAdmin() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        SystemAdminService admins = mock(SystemAdminService.class);
        WecomConnectionStatusStore wecomStore = mock(WecomConnectionStatusStore.class);
        UpdateDingTalkChannelRequest request = new UpdateDingTalkChannelRequest();
        request.setEnabled(true);
        request.setAppKey("bot-1");
        request.setAppSecret("secret");
        PlatformImChannelConfigVO saved = channel("WECOM", true, "bot-1");
        when(configService.updateWecom(100L, request)).thenReturn(saved);
        PlatformImChannelConfigController controller = new PlatformImChannelConfigController(
                configService, admins, mock(ImChannelRuntimeStatusService.class),
                mock(FeishuLongConnectionStatusStore.class), wecomStore);
        AutoWonderContext.get().setUserId(100L);

        PlatformImChannelConfigVO view = controller.updateWecom(request).getData();

        assertEquals("WECOM", view.getProvider());
        verify(admins).requireSystemAdmin(100L, "配置企业微信机器人", "access.admin.im_denied");
        verify(configService).updateWecom(100L, request);
    }

    @Test
    void disabledOrMissingBotShowsTheDerivedStateWithoutReadingRedis() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore wecomStore = mock(WecomConnectionStatusStore.class);
        when(configService.list(100L)).thenReturn(List.of(channel("WECOM", false, "bot-1")));
        AutoWonderContext.get().setUserId(100L);

        assertEquals("DISABLED", controller(configService, wecomStore)
                .list().getData().get(0).getConnectionStatus());

        when(configService.list(100L)).thenReturn(List.of(channel("WECOM", true, "")));
        assertEquals("NOT_CONFIGURED", controller(configService, wecomStore)
                .list().getData().get(0).getConnectionStatus());
    }

    @Test
    void callbackConfigurationWithoutAnyBotStillReturnsTheView() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        ImChannelConfigVO view = new ImChannelConfigVO();
        view.setProvider("WECOM");
        view.setSubscriptionMode("HTTP");
        view.setUnified(null);
        view.setNotify(null);
        when(configService.configuration("WECOM")).thenReturn(view);
        AutoWonderContext.get().setUserId(100L);

        ImChannelConfigVO result = controller(configService, mock(WecomConnectionStatusStore.class))
                .configuration("WECOM").getData();

        assertNull(result.getUnified());
        assertNull(result.getNotify());
    }

    @Test
    void httpRowsReportNotApplicableWithoutReadingTheSocketStore() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        WecomConnectionStatusStore wecomStore = mock(WecomConnectionStatusStore.class);
        PlatformImChannelConfigVO row = channel("WECOM", true, "bot-1");
        row.setSubscriptionMode("HTTP");
        when(configService.list(100L)).thenReturn(List.of(row));
        AutoWonderContext.get().setUserId(100L);

        assertEquals("NOT_APPLICABLE", controller(configService, wecomStore)
                .list().getData().get(0).getConnectionStatus());
        verifyNoInteractions(wecomStore);
    }

    @Test
    void missingStatusStoreOrReadFailureReportsUnknown() {
        PlatformImChannelConfigService configService = mock(PlatformImChannelConfigService.class);
        when(configService.list(100L)).thenReturn(List.of(channel("WECOM", true, "bot-1")));
        AutoWonderContext.get().setUserId(100L);

        PlatformImChannelConfigController withoutStore = new PlatformImChannelConfigController(
                configService, mock(SystemAdminService.class),
                mock(ImChannelRuntimeStatusService.class),
                mock(FeishuLongConnectionStatusStore.class));
        assertEquals("UNKNOWN", withoutStore.list().getData().get(0).getConnectionStatus());

        PlatformImChannelConfigService failing = mock(PlatformImChannelConfigService.class);
        when(failing.list(100L)).thenReturn(List.of(channel("WECOM", true, "bot-1")));
        when(failing.findNotify("WECOM")).thenThrow(new IllegalStateException("db down"));
        assertEquals("UNKNOWN", controller(failing, mock(WecomConnectionStatusStore.class))
                .list().getData().get(0).getConnectionStatus());
    }
}
