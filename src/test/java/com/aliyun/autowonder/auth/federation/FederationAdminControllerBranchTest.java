package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.auth.federation.dto.CreateConnectionRequest;
import com.aliyun.autowonder.auth.federation.dto.FederationConnectionVO;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FederationAdminControllerBranchTest {
    private static final Long ADMIN = 10000L;

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void reserveConnectionIsAdminGatedAndForwardsToRegistry() {
        var registry = mock(FederationRegistryService.class);
        var authConfig = mock(PlatformAuthConfigService.class);
        var admin = mock(SystemAdminService.class);
        var audit = mock(PlatformAuthAudit.class);
        var controller =
                new FederationAdminController(registry, authConfig, admin, audit);
        AutoWonderContext.get().setUserId(ADMIN);
        CreateConnectionRequest request = new CreateConnectionRequest();
        FederationConnectionVO reserved = new FederationConnectionVO();
        reserved.setId(11L);
        when(registry.reserveConnection(request)).thenReturn(reserved);

        FederationConnectionVO result = controller.reserveConnection(request).getData();

        assertSame(reserved, result);
        verify(admin).requireSystemAdmin(ADMIN, "创建 SSO 登录方式", "access.admin.federation_denied");
        verify(registry).reserveConnection(request);
    }

    @Test
    void rejectedReserveConnectionNeverReachesRegistry() {
        var registry = mock(FederationRegistryService.class);
        var authConfig = mock(PlatformAuthConfigService.class);
        var admin = mock(SystemAdminService.class);
        var audit = mock(PlatformAuthAudit.class);
        var controller =
                new FederationAdminController(registry, authConfig, admin, audit);
        AutoWonderContext.get().setUserId(ADMIN);
        doThrow(new com.aliyun.autowonder.common.error.BizException(
                        com.aliyun.autowonder.common.error.ErrorCode.UNAUTHORIZED))
                .when(admin)
                .requireSystemAdmin(any(), any(), any());

        assertThrows(
                com.aliyun.autowonder.common.error.BizException.class,
                () -> controller.reserveConnection(new CreateConnectionRequest()));
        verifyNoInteractions(registry, authConfig, audit);
    }
}
