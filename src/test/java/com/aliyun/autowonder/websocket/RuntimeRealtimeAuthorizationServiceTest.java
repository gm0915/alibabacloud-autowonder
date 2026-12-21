package com.aliyun.autowonder.websocket;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import com.aliyun.autowonder.workspace.WorkspaceMemberDO;

class RuntimeRealtimeAuthorizationServiceTest {
    @Test void onlyCurrentActiveReadableWorkspaceMembersCanSubscribe() {
        var dao=mock(WorkspaceMemberDao.class);var service=new RuntimeRealtimeAuthorizationService(dao);
        assertFalse(service.authorize(1,2,"runtimes:3"));assertFalse(service.authorize(1,2,"runtimes:01"));
        assertFalse(service.authorize(1,2,"runtimes:1:other"));verifyNoInteractions(dao);
        assertFalse(service.authorize(1,2,"runtimes:1"));
        var member=new WorkspaceMemberDO();member.setStatus(1);member.setAccessLevel("READ_ONLY");
        when(dao.findByWorkspaceAndUser(1L,2L)).thenReturn(member);
        assertTrue(service.authorize(1,2,"runtimes:1"));
        member.setStatus(0);assertFalse(service.authorize(1,2,"runtimes:1"));
        member.setStatus(1);member.setAccessLevel("UNKNOWN");assertFalse(service.authorize(1,2,"runtimes:1"));
    }
}
