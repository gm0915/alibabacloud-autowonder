package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomBindingControllerTest {

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    private static WecomBinding row() {
        WecomBinding row = new WecomBinding();
        row.setId(1L);
        row.setTenantId(5L);
        row.setPlatformConfigId(9L);
        row.setGroupId("wr-1");
        row.setAgentId(7L);
        row.setStatus("ENABLED");
        row.setVersion(0);
        row.setRouteVersion(2L);
        return row;
    }

    @Test
    void listsBindingsAsWebSocketSharedGroups() {
        WecomBindingService service = mock(WecomBindingService.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        when(service.list(5L)).thenReturn(List.of(row()));
        AutoWonderContext.get().setCurrentWorkspaceId(5L);
        WecomBindingController controller = new WecomBindingController(service, imConfigs);

        Result<List<WecomBindingController.View>> result = controller.list();

        assertTrue(result.isSuccess());
        assertEquals(1, result.getData().size());
        assertEquals("wr-1", result.getData().get(0).groupId());
        assertEquals("WebSocket", result.getData().get(0).transport());
        var callback = new PlatformImChannelConfigDO();
        callback.setProvider("WECOM");
        callback.setSubscriptionMode("HTTP");
        when(imConfigs.findNotify("WECOM")).thenReturn(callback);
        assertEquals("HTTP", controller.list().getData().get(0).transport());
        var longConnection = new PlatformImChannelConfigDO();
        longConnection.setProvider("WECOM");
        longConnection.setSubscriptionMode("LONG_CONNECTION");
        when(imConfigs.findNotify("WECOM")).thenReturn(longConnection);
        assertEquals("WebSocket", controller.list().getData().get(0).transport());
    }

    @Test
    void createRequiresTheSelectedWecomChannelAndWorkspaceScope() {
        WecomBindingService service = mock(WecomBindingService.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        when(service.save(5L, 100L, null,
                new WecomBindingService.Request("wr-1", 7L, "ENABLED", null))).thenReturn(row());
        AutoWonderContext.get().setCurrentWorkspaceId(5L);
        AutoWonderContext.get().setUserId(100L);
        WecomBindingController controller = new WecomBindingController(service, imConfigs);

        WecomBindingController.View view = controller.create(
                new WecomBindingService.Request("wr-1", 7L, "ENABLED", null)).getData();

        assertEquals(1L, view.id());
        verify(imConfigs).requireSelected("WECOM");
        verify(service).save(5L, 100L, null,
                new WecomBindingService.Request("wr-1", 7L, "ENABLED", null));
    }

    @Test
    void updateAndDeleteStayInsideTheWorkspace() {
        WecomBindingService service = mock(WecomBindingService.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        when(service.save(5L, 100L, 1L,
                new WecomBindingService.Request("wr-2", 7L, "DISABLED", 0))).thenReturn(row());
        AutoWonderContext.get().setCurrentWorkspaceId(5L);
        AutoWonderContext.get().setUserId(100L);
        WecomBindingController controller = new WecomBindingController(service, imConfigs);

        assertEquals(1L, controller.update(1L,
                new WecomBindingService.Request("wr-2", 7L, "DISABLED", 0)).getData().id());
        controller.delete(1L);

        verify(service).delete(5L, 1L);
    }
}
