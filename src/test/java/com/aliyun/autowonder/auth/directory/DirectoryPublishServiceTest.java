package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDao;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

class DirectoryPublishServiceTest {
    @Test
    void authoritativeDepartureRevokesOnlyItsManagedUserAndPersonalTokens() {
        var dao = mock(DirectoryWriteDao.class);
        var users = mock(UserDao.class);
        var evidence = mock(UserCreationEvidenceDao.class);
        var service = service(dao, users, evidence);
        var link = link();
        when(dao.link(1L, "employee")).thenReturn(link);
        var user = user();
        when(users.lockById(5L)).thenReturn(user);
        var object = object(0);
        service.writeUser(source(), object, Map.of("externalId", "employee"), true);
        verify(dao).suspension(1L, 5L, 1);
        verify(dao).revokePersonalTokens(5L);
        verify(dao).linkStatus(1L, "employee", "RELEASED");
        assertEquals(0, user.getStatus());
    }

    @Test
    void auxiliaryRemovalCannotGloballyDisableAnAccountAndRestorationDoesNotCreateRevocation() {
        var dao = mock(DirectoryWriteDao.class);
        var users = mock(UserDao.class);
        var evidence = mock(UserCreationEvidenceDao.class);
        var service = service(dao, users, evidence);
        when(dao.link(1L, "employee")).thenReturn(link());
        when(users.lockById(5L)).thenReturn(user());
        service.writeUser(source(), object(0), Map.of("externalId", "employee"), false);
        verify(dao, never()).suspension(anyLong(), anyLong(), anyInt());
        verify(dao, never()).revokePersonalTokens(anyLong());
        service.writeUser(source(), object(1), Map.of("externalId", "employee"), true);
        verify(dao).resume(1L, 5L);
        verify(dao, never()).suspension(anyLong(), anyLong(), anyInt());
    }

    @Test
    void highImpactBatchIsPersistedForReviewBeforeAnyObjectOrUserMutation() {
        var dao = mock(DirectoryWriteDao.class);
        var users = mock(UserDao.class);
        var objects = mock(DirectoryObjectDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        var proposals = mock(DirectoryProposalDao.class);
        var service =
                new DirectoryPublishService(
                        dao,
                        objects,
                        configs,
                        new DirectoryMappingService(),
                        users,
                        mock(UserCreationEvidenceDao.class));
        ReflectionTestUtils.setField(service, "proposals", proposals);
        when(dao.lockSource(1L)).thenReturn(source());
        var config = new DirectoryConfigurationDO();
        config.setVersion(2L);
        config.setCheckedVersion(2L);
        when(configs.required(1L)).thenReturn(config);
        when(configs.config(config)).thenReturn(Map.of("authoritative", true));
        when(configs.rules(config))
                .thenReturn(List.of(Map.of("target", "externalId", "sourcePath", "id")));
        when(objects.listBySource(1L)).thenReturn(List.of(object(1)));
        var result =
                new DirectoryPullResult(
                        List.of(object(0)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));
        var pending = new java.util.concurrent.atomic.AtomicReference<DirectoryProposalDO>();
        when(proposals.pending(eq(1L), eq(2L), anyString())).thenAnswer(call -> pending.get());
        when(proposals.insert(any()))
                .thenAnswer(
                        call -> {
                            pending.set(call.getArgument(0));
                            return 1;
                        });
        var outcome = service.publish(1L, 2L, result, false);
        var repeated = service.publish(1L, 2L, result, false);
        assertEquals(outcome.get("proposalId"), repeated.get("proposalId"));
        assertEquals("PENDING_REVIEW", outcome.get("status"));
        assertNotNull(outcome.get("proposalId"));
        verify(proposals).insert(any());
        verify(dao, never()).upsertObject(any());
        verifyNoInteractions(users);
    }

    @Test
    void newDirectoryAccountCarriesAllRequiredDatabaseDefaults() {
        var dao = mock(DirectoryWriteDao.class);
        var users = mock(UserDao.class);
        var evidence = mock(UserCreationEvidenceDao.class);
        when(users.insert(any()))
                .thenAnswer(
                        call -> {
                            UserDO inserted = call.getArgument(0);
                            inserted.setId(5L);
                            return 1;
                        });
        when(users.lockById(5L)).thenReturn(user());
        var service = service(dao, users, evidence);
        service.writeUser(
                source(),
                object(1),
                Map.of("externalId", "employee", "nickname", "N".repeat(65)),
                false);
        var captured = org.mockito.ArgumentCaptor.forClass(UserDO.class);
        verify(users).insert(captured.capture());
        assertEquals(0, captured.getValue().getVerificationInvalidated());
        assertEquals(0, captured.getValue().getStatus());
        assertEquals(0, captured.getValue().getIsAdmin());
        assertNull(captured.getValue().getEmail());
        assertNull(captured.getValue().getPasswordHash());
        assertNull(captured.getValue().getNickname());
        assertTrue(captured.getValue().getUsername().startsWith("dir_"));
    }

    private DirectoryPublishService service(
            DirectoryWriteDao dao, UserDao users, UserCreationEvidenceDao evidence) {
        var service =
                new DirectoryPublishService(
                        dao,
                        mock(DirectoryObjectDao.class),
                        mock(DirectoryConfigurationService.class),
                        new DirectoryMappingService(),
                        users,
                        evidence);
        ReflectionTestUtils.setField(service, "attributes", mock(DirectoryAttributeService.class));
        ReflectionTestUtils.setField(service, "roleService", mock(DirectoryRoleService.class));
        return service;
    }

    private DirectorySourceDO source() {
        var s = new DirectorySourceDO();
        s.setId(1L);
        s.setSourceType("SCIM");
        s.setEnabled(1);
        return s;
    }

    private DirectoryObjectDO object(int active) {
        var o = new DirectoryObjectDO();
        o.setObjectType("USER");
        o.setExternalId("employee");
        o.setActive(active);
        return o;
    }

    private DirectoryUserLinkDO link() {
        var l = new DirectoryUserLinkDO();
        l.setUserId(5L);
        l.setStatus("ACTIVE");
        return l;
    }

    private UserDO user() {
        var u = new UserDO();
        u.setId(5L);
        u.setStatus(0);
        u.setIsAdmin(0);
        return u;
    }
}
