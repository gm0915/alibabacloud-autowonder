package com.aliyun.autowonder.im;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.im.dto.ImBotConfigVO;
import com.aliyun.autowonder.im.dto.ImChannelConfigVO;
import com.aliyun.autowonder.im.dto.ImChannelImpactVO;
import com.aliyun.autowonder.im.dto.UpdateImChannelConfigRequest;
import com.aliyun.autowonder.integration.feishu.FeishuLongConnectionStatusStore;
import com.aliyun.autowonder.integration.wecom.WecomConnectionStatusStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformImChannelConfigurationControllerTest {

    private final PlatformImChannelConfigService configService =
            mock(PlatformImChannelConfigService.class);
    private final SystemAdminService systemAdminService = mock(SystemAdminService.class);
    private final PlatformImChannelConfigController controller =
            new PlatformImChannelConfigController(configService, systemAdminService);

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void configurationIsAdminOnlyAndReturnsTheWholeChannel() {
        AutoWonderContext.get().setUserId(10000L);
        ImChannelConfigVO vo = new ImChannelConfigVO();
        vo.setProvider("FEISHU");
        when(configService.configuration("FEISHU")).thenReturn(vo);

        assertEquals(vo, controller.configuration("FEISHU").getData());

        verify(systemAdminService).requireSystemAdmin(10000L,
                "配置消息渠道机器人", "access.admin.im_denied");
    }

    @Test
    void impactPreviewAndAtomicUpdateUseTheSameAdminGate() {
        AutoWonderContext.get().setUserId(10000L);
        UpdateImChannelConfigRequest request = new UpdateImChannelConfigRequest();
        ImChannelImpactVO impact = new ImChannelImpactVO();
        when(configService.previewImpact(10000L, "FEISHU", request)).thenReturn(impact);

        assertEquals(impact, controller.previewImpact("FEISHU", request).getData());
        verify(configService).previewImpact(10000L, "FEISHU", request);

        ImChannelConfigVO saved = new ImChannelConfigVO();
        when(configService.updateConfiguration(10000L, "FEISHU", request)).thenReturn(saved);
        assertEquals(saved, controller.updateConfiguration("FEISHU", request).getData());
        verify(configService).updateConfiguration(10000L, "FEISHU", request);
    }

    @Test
    void notificationStatusIsMirroredWhenOneConnectionServesBothPurposes() {
        AutoWonderContext.get().setUserId(10000L);
        FeishuLongConnectionStatusStore feishuStore = mock(FeishuLongConnectionStatusStore.class);
        PlatformImChannelConfigController controllerWithStatus =
                new PlatformImChannelConfigController(configService, systemAdminService, null,
                        feishuStore, null);
        ImChannelConfigVO vo = new ImChannelConfigVO();
        vo.setProvider("FEISHU");
        vo.setSubscriptionMode("LONG_CONNECTION");
        vo.setNotify(bot(10L, "cli_shared", true));
        vo.setGroup(bot(20L, "cli_shared", true));
        vo.setUnified(bot(20L, "cli_shared", true));
        when(configService.configuration("FEISHU")).thenReturn(vo);
        when(feishuStore.get(10L)).thenReturn(FeishuLongConnectionStatusStore.Status.CONNECTED);
        when(feishuStore.get(20L)).thenReturn(FeishuLongConnectionStatusStore.Status.CONNECTED);

        controllerWithStatus.configuration("FEISHU");

        assertEquals("CONNECTED", vo.getGroup().getConnectionStatus());
        assertEquals("CONNECTED", vo.getNotify().getConnectionStatus());
        assertEquals("CONNECTED", vo.getUnified().getConnectionStatus());
    }

    @Test
    void wecomConfigurationReportsDisabledAndConnectedStates() {
        AutoWonderContext.get().setUserId(10000L);
        WecomConnectionStatusStore wecomStore = mock(WecomConnectionStatusStore.class);
        PlatformImChannelConfigController controllerWithStatus =
                new PlatformImChannelConfigController(configService, systemAdminService, null,
                        null, wecomStore);
        ImChannelConfigVO vo = new ImChannelConfigVO();
        vo.setProvider("WECOM");
        vo.setUnified(bot(30L, "bot_1", true));
        when(configService.configuration("WECOM")).thenReturn(vo);
        PlatformImChannelConfigDO row = new PlatformImChannelConfigDO();
        row.setId(30L);
        when(configService.findNotify("WECOM")).thenReturn(row);
        when(wecomStore.get(30L)).thenReturn(WecomConnectionStatusStore.Status.CONNECTED);

        controllerWithStatus.configuration("WECOM");
        assertEquals("CONNECTED", vo.getUnified().getConnectionStatus());

        vo.getUnified().setEnabled(false);
        controllerWithStatus.configuration("WECOM");
        assertEquals("DISABLED", vo.getUnified().getConnectionStatus());
    }

    @Test
    void configurationStatusFillsMissingAndFailedStates() {
        AutoWonderContext.get().setUserId(10000L);
        FeishuLongConnectionStatusStore feishuStore = mock(FeishuLongConnectionStatusStore.class);
        PlatformImChannelConfigController controllerWithStatus =
                new PlatformImChannelConfigController(configService, systemAdminService, null,
                        feishuStore, null);
        ImChannelConfigVO vo = new ImChannelConfigVO();
        vo.setProvider("FEISHU");
        vo.setSubscriptionMode("LONG_CONNECTION");
        ImBotConfigVO notify = bot(null, "cli_n", true);
        ImBotConfigVO group = bot(20L, "cli_same", false);
        ImBotConfigVO unified = bot(20L, "cli_same", true);
        vo.setNotify(notify);
        vo.setGroup(group);
        vo.setUnified(unified);
        when(configService.configuration("FEISHU")).thenReturn(vo);
        when(feishuStore.get(20L)).thenThrow(new IllegalStateException("redis down"));

        controllerWithStatus.configuration("FEISHU");

        assertEquals("NOT_CONFIGURED", notify.getConnectionStatus());
        assertEquals("DISABLED", group.getConnectionStatus());
        assertEquals("UNKNOWN", unified.getConnectionStatus());
    }

    @Test
    void wecomConfigurationHandlesMissingStoreAndUnreadableState() {
        AutoWonderContext.get().setUserId(10000L);
        WecomConnectionStatusStore wecomStore = mock(WecomConnectionStatusStore.class);
        PlatformImChannelConfigController controllerWithStatus =
                new PlatformImChannelConfigController(configService, systemAdminService, null,
                        null, wecomStore);
        ImChannelConfigVO vo = new ImChannelConfigVO();
        vo.setProvider("WECOM");
        vo.setUnified(bot(30L, "bot_1", true));
        when(configService.configuration("WECOM")).thenReturn(vo);
        when(configService.findNotify("WECOM")).thenReturn(null);

        controllerWithStatus.configuration("WECOM");
        assertEquals("NOT_CONNECTED", vo.getUnified().getConnectionStatus());

        PlatformImChannelConfigDO row = new PlatformImChannelConfigDO();
        row.setId(30L);
        when(configService.findNotify("WECOM")).thenReturn(row);
        when(wecomStore.get(30L)).thenThrow(new IllegalStateException("redis down"));
        controllerWithStatus.configuration("WECOM");
        assertEquals("UNKNOWN", vo.getUnified().getConnectionStatus());

        PlatformImChannelConfigController withoutStore =
                new PlatformImChannelConfigController(configService, systemAdminService);
        withoutStore.configuration("WECOM");
        assertEquals("UNKNOWN", vo.getUnified().getConnectionStatus());
    }

    @Test
    void configurationHandlesNullPayloadsAndNullServiceResults() {
        AutoWonderContext.get().setUserId(10000L);
        FeishuLongConnectionStatusStore feishuStore = mock(FeishuLongConnectionStatusStore.class);
        PlatformImChannelConfigController controllerWithStatus =
                new PlatformImChannelConfigController(configService, systemAdminService, null,
                        feishuStore, null);

        when(configService.configuration("FEISHU")).thenReturn(null);
        assertEquals(null, controllerWithStatus.configuration("FEISHU").getData());

        ImChannelConfigVO feishu = new ImChannelConfigVO();
        feishu.setProvider("FEISHU");
        feishu.setSubscriptionMode("LONG_CONNECTION");
        when(configService.configuration("WECOM")).thenReturn(feishu);
        assertEquals(feishu, controllerWithStatus.configuration("WECOM").getData());

        ImChannelConfigVO wecom = new ImChannelConfigVO();
        wecom.setProvider("WECOM");
        when(configService.configuration("WECOM")).thenReturn(wecom);
        assertEquals(wecom, controllerWithStatus.configuration("WECOM").getData());
    }

    @Test
    void nonAdminCannotReadOrMutateTheChannelConfiguration() {
        AutoWonderContext.get().setUserId(10000L);
        doThrow(BizException.keyed(ErrorCode.NO_PERMISSION,
                "access.admin.im_denied", new Object[0], "no permission"))
                .when(systemAdminService)
                .requireSystemAdmin(anyLong(), anyString(), anyString());

        assertThrows(BizException.class, () -> controller.configuration("FEISHU"));
        assertThrows(BizException.class,
                () -> controller.previewImpact("FEISHU", new UpdateImChannelConfigRequest()));
        assertThrows(BizException.class,
                () -> controller.updateConfiguration("FEISHU", new UpdateImChannelConfigRequest()));
    }

    private static ImBotConfigVO bot(Long configId, String appKey, boolean enabled) {
        ImBotConfigVO bot = new ImBotConfigVO();
        bot.setConfigId(configId);
        bot.setAppKey(appKey);
        bot.setEnabled(enabled);
        return bot;
    }
}