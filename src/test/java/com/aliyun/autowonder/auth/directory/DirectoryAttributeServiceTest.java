package com.aliyun.autowonder.auth.directory;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDao;

import org.junit.jupiter.api.Test;

import java.util.*;

class DirectoryAttributeServiceTest {
    @Test
    void enterpriseEmailProjectionNeverTouchesLocalRecoveryEmail() {
        var dao = mock(DirectoryAttributeDao.class);
        var users = mock(UserDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        var writes = mock(DirectoryWriteDao.class);
        var evidence = mock(UserCreationEvidenceDao.class);
        when(configs.config(any())).thenReturn(Map.of());
        var user = new UserDO();
        user.setId(5L);
        user.setEmail("local@example.test");
        user.setVerifiedEmail("local@example.test");
        when(users.lockById(5L)).thenReturn(user);
        when(dao.values(5L, "email")).thenReturn(List.of(value(1L, "enterprise@example.test", 1)));
        new DirectoryAttributeService(dao, configs, writes, users, evidence)
                .apply(1L, 5L, Map.of("email", "enterprise@example.test"));
        verify(users).updateEnterpriseEmail(5L, "enterprise@example.test");
        verify(users, never()).updateEmail(anyLong(), anyString());
    }

    @Test
    void equalPriorityConflictsKeepExistingProfileAndRecordReason() {
        var dao = mock(DirectoryAttributeDao.class);
        var users = mock(UserDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        when(configs.config(any())).thenReturn(Map.of());
        when(users.lockById(5L)).thenReturn(new UserDO());
        when(dao.values(5L, "email"))
                .thenReturn(
                        List.of(
                                value(1L, "one@example.test", 1),
                                value(2L, "two@example.test", 1)));
        new DirectoryAttributeService(
                        dao,
                        configs,
                        mock(DirectoryWriteDao.class),
                        users,
                        mock(UserCreationEvidenceDao.class))
                .apply(1L, 5L, Map.of("email", "one@example.test"));
        verify(dao).conflict(1L, 5L, "email", "EQUAL_PRIORITY");
        verify(users, never()).updateEnterpriseEmail(anyLong(), anyString());
    }

    @Test
    void removingOneSourceFallsBackToAnotherWithoutClearingItsContribution() {
        var dao = mock(DirectoryAttributeDao.class);
        var users = mock(UserDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        when(configs.config(any())).thenReturn(Map.of());
        var user = new UserDO();
        user.setEnterpriseEmail("old@example.test");
        when(users.lockById(5L)).thenReturn(user);
        when(dao.projection(5L, "email")).thenReturn(value(1L, "old@example.test", 2));
        when(dao.values(5L, "email")).thenReturn(List.of(value(2L, "fallback@example.test", 1)));
        var fields = new LinkedHashMap<String, Object>();
        fields.put("email", null);
        new DirectoryAttributeService(
                        dao,
                        configs,
                        mock(DirectoryWriteDao.class),
                        users,
                        mock(UserCreationEvidenceDao.class))
                .apply(1L, 5L, fields);
        verify(dao).remove(1L, 5L, "email");
        verify(users).updateEnterpriseEmail(5L, "fallback@example.test");
        verify(dao, never()).remove(2L, 5L, "email");
    }

    @Test
    void manualChangeSinceProjectionBlocksFurtherDirectoryWrites() {
        var dao = mock(DirectoryAttributeDao.class);
        var users = mock(UserDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        when(configs.config(any())).thenReturn(Map.of());
        var user = new UserDO();
        user.setNickname("Manual");
        when(users.lockById(5L)).thenReturn(user);
        var prior = value(1L, "Old", 0);
        prior.setTarget("nickname");
        when(dao.projection(5L, "nickname")).thenReturn(prior);
        new DirectoryAttributeService(
                        dao,
                        configs,
                        mock(DirectoryWriteDao.class),
                        users,
                        mock(UserCreationEvidenceDao.class))
                .apply(1L, 5L, Map.of("nickname", "New"));
        verify(dao).conflict(1L, 5L, "nickname", "MANUAL_OWNERSHIP");
        verify(users, never()).updateNickname(anyLong(), anyString());
    }

    @Test
    void targetCapacityConflictsPreserveRawValuesAndExistingProfile() {
        var dao = mock(DirectoryAttributeDao.class);
        var users = mock(UserDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        when(configs.config(any())).thenReturn(Map.of());
        var service =
                new DirectoryAttributeService(
                        dao,
                        configs,
                        mock(DirectoryWriteDao.class),
                        users,
                        mock(UserCreationEvidenceDao.class));
        service.apply(
                1L,
                5L,
                Map.of(
                        "nickname",
                        "n".repeat(65),
                        "phone",
                        "1".repeat(33),
                        "email",
                        "e".repeat(129)));
        for (String target : List.of("nickname", "phone", "email"))
            verify(dao).conflict(1L, 5L, target, "VALUE_TOO_LONG");
        verify(dao, never()).contribute(any());
        verifyNoInteractions(users);
        org.junit.jupiter.api.Assertions.assertTrue(
                DirectoryAttributeService.fits("nickname", "😀".repeat(64)));
        org.junit.jupiter.api.Assertions.assertFalse(
                DirectoryAttributeService.fits("nickname", "😀".repeat(65)));
    }

    private DirectoryAttributeValueDO value(Long source, String text, int priority) {
        var value = new DirectoryAttributeValueDO();
        value.setSourceId(source);
        value.setUserId(5L);
        value.setTarget("email");
        value.setValue(text);
        value.setPriority(priority);
        return value;
    }
}
