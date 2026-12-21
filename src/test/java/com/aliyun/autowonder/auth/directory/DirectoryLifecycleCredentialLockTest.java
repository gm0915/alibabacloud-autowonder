package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.util.*;

class DirectoryLifecycleCredentialLockTest {
    @Test
    void locksUserBeforeCurrentReadAndDoesNotTrustStaleAggregateReads() {
        var dao = mock(DirectoryWriteDao.class);
        var users = mock(com.aliyun.autowonder.user.UserDao.class);
        var user = new com.aliyun.autowonder.user.UserDO();
        user.setStatus(0);
        when(users.lockById(5L)).thenReturn(user);
        when(dao.suspensionCount(5L)).thenReturn(0);
        var latest = new DirectorySuspensionDO();
        latest.setActive(1);
        latest.setRevokedAt(new Date(2000));
        when(dao.lockSuspensions(5L)).thenReturn(List.of(latest));
        var service = new DirectoryLifecycleService(dao);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "users", users);
        assertThrows(
                RuntimeException.class,
                () -> service.lockForCredentialOperation(5L, new Date(1000)));
        var order = inOrder(users, dao);
        order.verify(users).lockById(5L);
        order.verify(dao).lockSuspensions(5L);
        verify(dao, never()).suspensionCount(5L);
    }

    @Test
    void legacyStatusOneWithUsableLocalCredentialKeepsExistingResetEligibility() {
        var dao = mock(DirectoryWriteDao.class);
        var users = mock(com.aliyun.autowonder.user.UserDao.class);
        var user = new com.aliyun.autowonder.user.UserDO();
        user.setStatus(1);
        user.setPasswordHash("legacy-usable-hash");
        when(users.lockById(5L)).thenReturn(user);
        when(dao.lockSuspensions(5L)).thenReturn(List.of());
        var service = new DirectoryLifecycleService(dao);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "users", users);
        assertDoesNotThrow(() -> service.lockForCredentialOperation(5L, new Date()));
        user.setPasswordHash("DEACTIVATED");
        assertThrows(
                RuntimeException.class, () -> service.lockForCredentialOperation(5L, new Date()));
    }

    @Test
    void restorationKeepsTheCutoffAndOnlyNewProofCanProceed() {
        var dao = mock(DirectoryWriteDao.class);
        var users = mock(com.aliyun.autowonder.user.UserDao.class);
        var user = new com.aliyun.autowonder.user.UserDO();
        user.setStatus(0);
        when(users.lockById(5L)).thenReturn(user);
        var restored = new DirectorySuspensionDO();
        restored.setActive(0);
        restored.setRevokedAt(new Date(2000));
        when(dao.lockSuspensions(5L)).thenReturn(List.of(restored));
        var service = new DirectoryLifecycleService(dao);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "users", users);
        assertThrows(
                RuntimeException.class,
                () -> service.lockForCredentialOperation(5L, new Date(2000)));
        assertDoesNotThrow(() -> service.lockForCredentialOperation(5L, new Date(2001)));
    }
}
