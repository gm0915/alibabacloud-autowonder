package com.aliyun.autowonder.user.origin;

import com.aliyun.autowonder.auth.directory.DirectorySourceDO;
import com.aliyun.autowonder.auth.directory.DirectorySourceDao;
import com.aliyun.autowonder.auth.directory.DirectoryUserLinkDO;
import com.aliyun.autowonder.auth.directory.DirectoryUserLinkDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.user.origin.dto.RegisteredUserPageVO;
import com.aliyun.autowonder.user.origin.dto.RegisteredUserVO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The registered-user list is a thin paging shell over one query pair, so what matters is the
 * normalization contract (ALL/null/unknown, page defaults and cap, DELETED short-circuit) and the
 * batched managed-source decoration.
 */
class RegisteredUserAdminServiceTest {

    private final RegisteredUserDao registeredUserDao = mock(RegisteredUserDao.class);
    private final DirectoryUserLinkDao directoryUserLinkDao = mock(DirectoryUserLinkDao.class);
    private final DirectorySourceDao directorySourceDao = mock(DirectorySourceDao.class);
    private final RegisteredUserAdminService service = new RegisteredUserAdminService(
            registeredUserDao, directoryUserLinkDao, directorySourceDao);

    @Test
    void creationPermissionFilterAndProfileProjectionUseTheSamePage() {
        RegisteredUserRow row = row(1L, "alice", "Alice");
        row.setEmail("alice@example.com");
        row.setStatus(0);
        row.setIsAdmin(1);
        var permissions = mock(com.aliyun.autowonder.user.WorkspaceCreationPermissionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "creationPermissionService", permissions);
        when(permissions.globalDefaultAllowed()).thenReturn(true);
        when(permissions.canCreate(row)).thenReturn(true);
        when(registeredUserDao.countFiltered(null, null, null, true, true)).thenReturn(1L);
        when(registeredUserDao.pageFiltered(null, null, null, true, true, 0, 20)).thenReturn(List.of(row));

        RegisteredUserPageVO result = service.page(null, null, null, true, 1, 20);

        assertEquals(1L, result.getTotal());
        assertEquals("alice@example.com", result.getList().get(0).getEmail());
        assertEquals("NORMAL", result.getList().get(0).getStatus());
        assertEquals(true, result.getList().get(0).getIsAdmin());
        assertEquals(true, result.getList().get(0).getCanCreateWorkspace());
    }

    @Test
    void pageDefaultsToOneAndTwentyWithZeroOffset() {
        when(registeredUserDao.count(null, null, null)).thenReturn(3L);
        when(registeredUserDao.page(null, null, null, 0, 20))
                .thenReturn(List.of(row(1L, "alice", "Alice")));

        RegisteredUserPageVO result = service.page(null, null, null, null, null);

        assertEquals(1, result.getPageNum());
        assertEquals(20, result.getPageSize());
        assertEquals(3L, result.getTotal());
        assertEquals(1, result.getList().size());
        verify(registeredUserDao).page(null, null, null, 0, 20);
    }

    @Test
    void pageSizeIsCappedAtOneHundredAndPageFloorsAtOne() {
        when(registeredUserDao.count(null, null, null)).thenReturn(0L);
        when(registeredUserDao.page(null, null, null, 0, 100)).thenReturn(List.of());

        RegisteredUserPageVO result = service.page(null, null, null, 0, 1000);

        assertEquals(1, result.getPageNum());
        assertEquals(100, result.getPageSize());
        verify(registeredUserDao).page(null, null, null, 0, 100);
    }

    @Test
    void offsetFollowsPageAndSize() {
        when(registeredUserDao.count(null, null, null)).thenReturn(0L);
        when(registeredUserDao.page(null, null, null, 100, 50)).thenReturn(List.of());

        service.page(null, null, null, 3, 50);

        verify(registeredUserDao).page(null, null, null, 100, 50);
    }

    @Test
    void statusAndTypeFiltersNormalizeToNumericColumns() {
        when(registeredUserDao.count("ali", 0, 1)).thenReturn(0L);
        when(registeredUserDao.page("ali", 0, 1, 0, 20)).thenReturn(List.of());

        service.page("ali", "normal", "admin", 1, 20);

        verify(registeredUserDao).count("ali", 0, 1);
        verify(registeredUserDao).page("ali", 0, 1, 0, 20);
    }

    @Test
    void deactivatedPendingReviewAndAllMapToTheirColumns() {
        when(registeredUserDao.count(null, 1, null)).thenReturn(0L);
        when(registeredUserDao.page(null, 1, null, 0, 20)).thenReturn(List.of());
        when(registeredUserDao.count(null, 2, 0)).thenReturn(0L);
        when(registeredUserDao.page(null, 2, 0, 0, 20)).thenReturn(List.of());
        when(registeredUserDao.count(null, null, null)).thenReturn(0L);
        when(registeredUserDao.page(null, null, null, 0, 20)).thenReturn(List.of());

        service.page(null, "DEACTIVATED", null, 1, 20);
        service.page(null, "pending_review", "user", 1, 20);
        service.page(null, "ALL", "ALL", 1, 20);

        verify(registeredUserDao).count(null, 1, null);
        verify(registeredUserDao).count(null, 2, 0);
        verify(registeredUserDao).count(null, null, null);
    }

    @Test
    void deletedStatusReturnsAnEmptyPageWithoutQuerying() {
        RegisteredUserPageVO result = service.page("ali", "DELETED", "ADMIN", 2, 50);

        assertEquals(2, result.getPageNum());
        assertEquals(50, result.getPageSize());
        assertEquals(0L, result.getTotal());
        assertTrue(result.getList().isEmpty());
        verifyNoInteractions(registeredUserDao);
        verifyNoInteractions(directoryUserLinkDao, directorySourceDao);
    }

    @Test
    void unknownStatusOrTypeIsAParameterError() {
        assertEquals(ErrorCode.PARAM_INVALID.getCode(),
                assertThrows(BizException.class,
                        () -> service.page(null, "ARCHIVED", null, 1, 20)).getCode());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(),
                assertThrows(BizException.class,
                        () -> service.page(null, null, "OWNER", 1, 20)).getCode());
    }

    @Test
    void keywordIsTrimmedAndBlankBecomesNoFilter() {
        when(registeredUserDao.count("alice", null, null)).thenReturn(0L);
        when(registeredUserDao.page("alice", null, null, 0, 20)).thenReturn(List.of());
        when(registeredUserDao.count(null, null, null)).thenReturn(0L);
        when(registeredUserDao.page(null, null, null, 0, 20)).thenReturn(List.of());

        service.page("  alice  ", null, null, 1, 20);
        service.page("   ", null, null, 1, 20);

        verify(registeredUserDao).page("alice", null, null, 0, 20);
        verify(registeredUserDao).page(null, null, null, 0, 20);
    }

    @Test
    void managedSourcesAreMappedThroughActiveLinks() {
        when(registeredUserDao.count(null, null, null)).thenReturn(2L);
        when(registeredUserDao.page(null, null, null, 0, 20)).thenReturn(List.of(
                row(1L, "alice", "Alice"), row(2L, "bob", "Bob")));
        when(directorySourceDao.listAll()).thenReturn(List.of(
                directorySource(9L, "LDAP"), directorySource(7L, "Feishu Corp")));
        when(directoryUserLinkDao.listActiveByUserIds(any())).thenReturn(List.of(
                directoryLink(9L, 1L), directoryLink(7L, 1L)));

        RegisteredUserPageVO result = service.page(null, null, null, 1, 20);

        RegisteredUserVO alice = result.getList().get(0);
        assertEquals(1L, alice.getId());
        assertEquals("alice", alice.getUsername());
        assertEquals("Alice", alice.getNickname());
        assertEquals("SELF_REGISTRATION", alice.getCreationOrigin());
        assertEquals(List.of("Feishu Corp", "LDAP"), alice.getManagedSources());

        RegisteredUserVO bob = result.getList().get(1);
        assertTrue(bob.getManagedSources().isEmpty());
        verify(directoryUserLinkDao).listActiveByUserIds(any());
    }

    @Test
    void emptyPageSkipsTheManagedSourceLookups() {
        when(registeredUserDao.count(null, null, null)).thenReturn(0L);
        when(registeredUserDao.page(null, null, null, 0, 20)).thenReturn(List.of());

        RegisteredUserPageVO result = service.page(null, null, null, 1, 20);

        assertTrue(result.getList().isEmpty());
        verify(directoryUserLinkDao, never()).listActiveByUserIds(any());
        verify(directorySourceDao, never()).listAll();
    }

    private static RegisteredUserRow row(Long id, String username, String nickname) {
        RegisteredUserRow row = new RegisteredUserRow();
        row.setId(id);
        row.setUsername(username);
        row.setNickname(nickname);
        return row;
    }

    private static DirectorySourceDO directorySource(Long id, String name) {
        DirectorySourceDO source = new DirectorySourceDO();
        source.setId(id);
        source.setName(name);
        return source;
    }

    private static DirectoryUserLinkDO directoryLink(Long sourceId, Long userId) {
        DirectoryUserLinkDO link = new DirectoryUserLinkDO();
        link.setSourceId(sourceId);
        link.setUserId(userId);
        link.setStatus("ACTIVE");
        return link;
    }
}