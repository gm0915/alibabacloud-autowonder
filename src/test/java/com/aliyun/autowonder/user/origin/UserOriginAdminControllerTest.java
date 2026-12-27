package com.aliyun.autowonder.user.origin;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.user.origin.dto.RegisteredUserPageVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The registered list is platform-admin gated and forwards the raw filters (including the
 * accepted-but-unused {@code canCreateWorkspace}) to the service.
 */
class UserOriginAdminControllerTest {

    private static final long ADMIN_ID = 10000L;
    private static final String ADMIN_ACTION = "查看用户创建来源";

    private final RegisteredUserAdminService registeredUserAdminService =
            mock(RegisteredUserAdminService.class);
    private final SystemAdminService systemAdminService = mock(SystemAdminService.class);
    private final UserOriginAdminController controller = new UserOriginAdminController(
            registeredUserAdminService, systemAdminService);

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void registeredListIsGatedAndForwardsTheFilters() {
        AutoWonderContext.get().setUserId(ADMIN_ID);
        RegisteredUserPageVO page = new RegisteredUserPageVO();
        when(registeredUserAdminService.page("ali", "NORMAL", "USER", false, 2, 50)).thenReturn(page);

        Result<RegisteredUserPageVO> result = controller.registered(
                "ali", "NORMAL", "USER", false, 2, 50);

        InOrder order = inOrder(systemAdminService, registeredUserAdminService);
        order.verify(systemAdminService).requireSystemAdmin(ADMIN_ID, ADMIN_ACTION);
        order.verify(registeredUserAdminService).page("ali", "NORMAL", "USER", false, 2, 50);
        assertSame(page, result.getData());
    }
}