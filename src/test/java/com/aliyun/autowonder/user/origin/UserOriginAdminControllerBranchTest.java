package com.aliyun.autowonder.user.origin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.user.origin.dto.RegisteredUserPageVO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserOriginAdminControllerBranchTest {
    private static final long ADMIN_ID = 10000L;

    private RegisteredUserAdminService registeredUserAdminService;
    private SystemAdminService systemAdminService;
    private UserOriginAdminController controller;

    @BeforeEach
    void setUp() {
        registeredUserAdminService = mock(RegisteredUserAdminService.class);
        systemAdminService = mock(SystemAdminService.class);
        controller =
                new UserOriginAdminController(registeredUserAdminService, systemAdminService);
        AutoWonderContext.get().setUserId(ADMIN_ID);
    }

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void canCreateWorkspaceFilterSwitchesBetweenPagedOverloads() {
        RegisteredUserPageVO unfiltered = new RegisteredUserPageVO();
        RegisteredUserPageVO filtered = new RegisteredUserPageVO();
        when(registeredUserAdminService.page("ali", "NORMAL", "USER", 2, 50))
                .thenReturn(unfiltered);
        when(registeredUserAdminService.page("ali", "NORMAL", "USER", true, 2, 50))
                .thenReturn(filtered);

        assertSame(
                unfiltered,
                controller.registered("ali", "NORMAL", "USER", null, 2, 50).getData());
        verify(registeredUserAdminService).page("ali", "NORMAL", "USER", 2, 50);

        assertSame(
                filtered,
                controller.registered("ali", "NORMAL", "USER", true, 2, 50).getData());
        verify(registeredUserAdminService).page("ali", "NORMAL", "USER", true, 2, 50);

        controller.registered(null, null, null, false, 1, 20);
        verify(registeredUserAdminService).page(null, null, null, false, 1, 20);

        verify(systemAdminService, times(3))
                .requireSystemAdmin(ADMIN_ID, "查看用户创建来源");
    }
}
