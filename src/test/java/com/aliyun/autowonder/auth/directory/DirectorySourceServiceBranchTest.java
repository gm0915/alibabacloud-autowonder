package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.dto.DirectorySourceVO;
import com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

/** Branch coverage for source update validation through the locking write DAO. */
class DirectorySourceServiceBranchTest {

    private final DirectorySourceDao directorySourceDao = mock(DirectorySourceDao.class);
    private final FederationConnectionDao federationConnectionDao =
            mock(FederationConnectionDao.class);
    private final DirectoryWriteDao writeDao = mock(DirectoryWriteDao.class);
    private final DirectorySourceService service =
            new DirectorySourceService(directorySourceDao, federationConnectionDao);

    DirectorySourceServiceBranchTest() {
        ReflectionTestUtils.setField(service, "writeDao", writeDao);
    }

    @Test
    void updateSourceUsesWriteDaoLockAndRejectsMissingRow() {
        when(writeDao.lockSource(7L)).thenReturn(null);
        BizException error =
                assertThrows(
                        BizException.class, () -> service.updateSource(7L, new UpdateDirectorySourceRequest()));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_NOT_FOUND.getCode(), error.getCode());
        verify(writeDao).lockSource(7L);
    }

    @Test
    void updateSourceWithNullRequestPreservesCurrentFields() {
        var source = source(7L, "Feishu Corp");
        source.setEnabled(1);
        when(writeDao.lockSource(7L)).thenReturn(source);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);

        DirectorySourceVO vo = service.updateSource(7L, null);

        assertEquals("Feishu Corp", source.getName());
        assertEquals(1, source.getEnabled());
        assertEquals("DIRECTORY", vo.getPurpose());
        verify(directorySourceDao).update(source);
    }

    @Test
    void updateSourceRejectsInvalidCurrentNameAndBoundaryNames() {
        var unnamed = source(7L, null);
        when(writeDao.lockSource(7L)).thenReturn(unnamed);
        BizException missingName =
                assertThrows(
                        BizException.class,
                        () -> service.updateSource(7L, new UpdateDirectorySourceRequest()));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_NAME_INVALID.getCode(),
                missingName.getCode());

        var source = source(7L, "Feishu Corp");
        when(writeDao.lockSource(7L)).thenReturn(source);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);
        var boundary = new UpdateDirectorySourceRequest();
        boundary.setName("  " + "a".repeat(128) + "  ");

        service.updateSource(7L, boundary);

        assertEquals(128, source.getName().length());
        assertEquals("a".repeat(128), source.getName());
    }

    @Test
    void updateSourceRejectsUnsupportedEnabledValuesAndUncheckedConfiguration() {
        var source = source(7L, "Feishu Corp");
        source.setEnabled(0);
        when(writeDao.lockSource(7L)).thenReturn(source);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);

        var negative = new UpdateDirectorySourceRequest();
        negative.setEnabled(-1);
        BizException statusError =
                assertThrows(BizException.class, () -> service.updateSource(7L, negative));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_STATUS_INVALID.getCode(),
                statusError.getCode());

        var enable = new UpdateDirectorySourceRequest();
        enable.setEnabled(1);

        when(writeDao.configuration(7L)).thenReturn(null);
        BizException noConfig =
                assertThrows(BizException.class, () -> service.updateSource(7L, enable));
        assertEquals(ErrorCode.FEDERATION_CONFIG_INVALID.getCode(), noConfig.getCode());

        var config = new DirectoryConfigurationDO();
        config.setVersion(2L);
        config.setCheckedVersion(1L);
        when(writeDao.configuration(7L)).thenReturn(config);
        BizException stale =
                assertThrows(BizException.class, () -> service.updateSource(7L, enable));
        assertEquals(ErrorCode.FEDERATION_CONFIG_INVALID.getCode(), stale.getCode());
        verify(directorySourceDao, never()).update(any());

        config.setCheckedVersion(2L);
        DirectorySourceVO vo = service.updateSource(7L, enable);
        assertEquals(1, source.getEnabled());
        assertEquals(1, vo.getEnabled());
        verify(directorySourceDao).update(source);

        var pause = new UpdateDirectorySourceRequest();
        pause.setEnabled(0);
        when(writeDao.configuration(7L)).thenReturn(null);
        service.updateSource(7L, pause);
        assertEquals(0, source.getEnabled());
        verify(directorySourceDao, times(2)).update(source);
    }

    @Test
    void updateSourceValidatesNewConnectionAgainstObjectsAndOwnership() {
        var source = source(7L, "Feishu Corp");
        when(writeDao.lockSource(7L)).thenReturn(source);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);
        var link = new UpdateDirectorySourceRequest();
        link.setConnectionId(12L);

        when(writeDao.objectCount(7L)).thenReturn(1L);
        BizException hasObjects =
                assertThrows(BizException.class, () -> service.updateSource(7L, link));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT.getCode(),
                hasObjects.getCode());
        verify(federationConnectionDao, never()).findById(any());

        when(writeDao.objectCount(7L)).thenReturn(0L);
        when(federationConnectionDao.findById(12L)).thenReturn(null);
        BizException unknown =
                assertThrows(BizException.class, () -> service.updateSource(7L, link));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT.getCode(), unknown.getCode());

        when(federationConnectionDao.findById(12L)).thenReturn(connection(12L, "飞书登录"));
        when(directorySourceDao.findByConnectionId(12L)).thenReturn(source(8L, "Other"));
        BizException taken =
                assertThrows(BizException.class, () -> service.updateSource(7L, link));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT.getCode(), taken.getCode());

        when(directorySourceDao.findByConnectionId(12L)).thenReturn(source);
        DirectorySourceVO vo = service.updateSource(7L, link);
        assertEquals(12L, source.getConnectionId());
        assertEquals("MIXED", vo.getPurpose());
        assertEquals("飞书登录", vo.getConnectionName());
    }

    @Test
    void updateSourceSkipsRevalidationWhenConnectionUnchanged() {
        var source = source(7L, "Feishu Corp");
        source.setConnectionId(11L);
        when(writeDao.lockSource(7L)).thenReturn(source);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);
        when(federationConnectionDao.findById(11L)).thenReturn(connection(11L, "现有连接"));
        var request = new UpdateDirectorySourceRequest();
        request.setConnectionId(11L);
        request.setClearConnection(false);

        DirectorySourceVO vo = service.updateSource(7L, request);

        assertEquals(11L, source.getConnectionId());
        assertEquals("MIXED", vo.getPurpose());
        verify(writeDao, never()).objectCount(anyLong());
        verify(directorySourceDao, never()).findByConnectionId(any());
    }

    @Test
    void clearConnectionConflictsWithExplicitConnectionAndClearsOtherwise() {
        var source = source(7L, "Feishu Corp");
        source.setConnectionId(11L);
        when(writeDao.lockSource(7L)).thenReturn(source);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);
        var both = new UpdateDirectorySourceRequest();
        both.setClearConnection(true);
        both.setConnectionId(12L);
        BizException error =
                assertThrows(BizException.class, () -> service.updateSource(7L, both));
        assertEquals(ErrorCode.FEDERATION_CONFIG_INVALID.getCode(), error.getCode());

        var clear = new UpdateDirectorySourceRequest();
        clear.setClearConnection(true);
        DirectorySourceVO vo = service.updateSource(7L, clear);
        assertNull(source.getConnectionId());
        assertEquals("DIRECTORY", vo.getPurpose());
    }

    @Test
    void detailProjectionReportsBlankAndPresentCredentialHash() {
        var blankHash = source(1L, "Blank");
        blankHash.setCredentialHash("   ");
        var presentHash = source(2L, "Present");
        presentHash.setCredentialHash("digest");
        presentHash.setConnectionId(9L);
        when(directorySourceDao.listAll()).thenReturn(List.of(blankHash, presentHash));
        when(federationConnectionDao.findById(9L)).thenReturn(connection(9L, "Conn"));

        List<DirectorySourceVO> details = service.listSourceDetails();

        assertFalse(details.get(0).isCredentialConfigured());
        assertTrue(details.get(1).isCredentialConfigured());
        assertEquals("MIXED", details.get(1).getPurpose());
        assertEquals("Conn", details.get(1).getConnectionName());
    }

    private static DirectorySourceDO source(Long id, String name) {
        var source = new DirectorySourceDO();
        source.setId(id);
        source.setName(name);
        source.setSourceType("FEISHU");
        source.setEnabled(0);
        return source;
    }

    private static FederationConnectionDO connection(Long id, String name) {
        var connection = new FederationConnectionDO();
        connection.setId(id);
        connection.setName(name);
        return connection;
    }
}
