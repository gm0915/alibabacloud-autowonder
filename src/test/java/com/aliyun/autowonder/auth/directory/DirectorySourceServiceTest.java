package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aliyun.autowonder.auth.directory.dto.DirectorySourceVO;
import com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

/**
 * Source lookup, the management projection and the by-sourceId write path. Ordering comes from the
 * SQL ({@code ORDER BY id ASC}); the service must not filter paused sources, because the console
 * has to show and re-enable them.
 */
class DirectorySourceServiceTest {

    private final DirectorySourceDao directorySourceDao = mock(DirectorySourceDao.class);
    private final FederationConnectionDao federationConnectionDao =
            mock(FederationConnectionDao.class);
    private final DirectorySourceService service =
            new DirectorySourceService(directorySourceDao, federationConnectionDao);

    @Test
    void listSourcesProjectsIdAndNameForEverySource() {
        when(directorySourceDao.listAll())
                .thenReturn(List.of(source(1L, "Feishu Corp"), source(2L, "Paused LDAP")));

        List<DirectorySourceService.SourceItem> items = service.listSources();

        assertEquals(2, items.size());
        assertEquals(1L, items.get(0).getId());
        assertEquals("Feishu Corp", items.get(0).getName());
        assertEquals(2L, items.get(1).getId());
        assertEquals("Paused LDAP", items.get(1).getName());
        verify(directorySourceDao).listAll();
    }

    @Test
    void listSourceDetailsProjectsPurposeLinkAndMaskedCredential() {
        DirectorySourceDO standalone = source(1L, "SCIM staff");
        standalone.setSourceType("SCIM");
        standalone.setTenantScope("tenant-a");
        standalone.setCredentialHash("sha256-digest");
        standalone.setCredentialHint("****1234");
        standalone.setEnabled(0);
        Date lastSync = new Date(1764576000000L);
        standalone.setLastSuccessfulSyncAt(lastSync);

        DirectorySourceDO mixed = source(2L, "DingTalk staff");
        mixed.setSourceType("DINGTALK");
        mixed.setConnectionId(11L);
        when(directorySourceDao.listAll()).thenReturn(List.of(standalone, mixed));
        when(federationConnectionDao.findById(11L)).thenReturn(connection(11L, "员工 SSO"));

        List<DirectorySourceVO> items = service.listSourceDetails();

        assertEquals(2, items.size());
        DirectorySourceVO first = items.get(0);
        assertEquals("DIRECTORY", first.getPurpose());
        assertEquals("SCIM", first.getSourceType());
        assertNull(first.getConnectionId());
        assertEquals("tenant-a", first.getTenantScope());
        assertTrue(first.isCredentialConfigured());
        assertEquals("****1234", first.getCredentialHint());
        assertEquals(0, first.getEnabled());
        assertEquals(lastSync, first.getLastSuccessfulSyncAt());

        DirectorySourceVO second = items.get(1);
        assertEquals("MIXED", second.getPurpose());
        assertEquals(11L, second.getConnectionId());
        assertEquals("员工 SSO", second.getConnectionName());
        assertFalse(second.isCredentialConfigured());
    }

    @Test
    void listSourceDetailsToleratesDanglingConnectionReference() {
        DirectorySourceDO mixed = source(2L, "DingTalk staff");
        mixed.setConnectionId(99L);
        when(directorySourceDao.listAll()).thenReturn(List.of(mixed));
        when(federationConnectionDao.findById(99L)).thenReturn(null);

        DirectorySourceVO vo = service.listSourceDetails().get(0);

        assertEquals("MIXED", vo.getPurpose());
        assertNull(vo.getConnectionName());
    }

    @Test
    void getSourceProjectsTheRow() {
        DirectorySourceDO source = source(7L, "Feishu Corp");
        when(directorySourceDao.findById(7L)).thenReturn(source);

        DirectorySourceVO vo = service.getSource(7L);

        assertEquals(7L, vo.getId());
        assertEquals("Feishu Corp", vo.getName());
    }

    @Test
    void findRequiredReturnsTheSource() {
        DirectorySourceDO source = source(7L, "Feishu Corp");
        when(directorySourceDao.findById(7L)).thenReturn(source);

        assertEquals(source, service.findRequired(7L));
    }

    @Test
    void missingSourceIsNotFound() {
        when(directorySourceDao.findById(404L)).thenReturn(null);

        BizException missing = assertThrows(BizException.class, () -> service.findRequired(404L));
        assertEquals(ErrorCode.FEDERATION_DIRECTORY_SOURCE_NOT_FOUND.getCode(), missing.getCode());

        BizException nullId = assertThrows(BizException.class, () -> service.findRequired(null));
        assertEquals(ErrorCode.FEDERATION_DIRECTORY_SOURCE_NOT_FOUND.getCode(), nullId.getCode());
    }

    @Test
    void updateSourceMergesOnlyProvidedFieldsAndReadsBack() {
        DirectorySourceDO source = source(7L, "Feishu Corp");
        source.setSourceType("FEISHU");
        source.setConnectionId(11L);
        source.setTenantScope("tenant-a");
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(federationConnectionDao.findById(12L)).thenReturn(connection(12L, "飞书登录"));
        when(directorySourceDao.findByConnectionId(12L)).thenReturn(null);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);

        UpdateDirectorySourceRequest request = new UpdateDirectorySourceRequest();
        request.setName("  Feishu Staff  ");
        request.setEnabled(0);
        request.setConnectionId(12L);

        DirectorySourceVO vo = service.updateSource(7L, request);

        assertEquals("Feishu Staff", source.getName());
        assertEquals(0, source.getEnabled());
        assertEquals(12L, source.getConnectionId());
        assertEquals("tenant-a", source.getTenantScope());
        assertEquals("MIXED", vo.getPurpose());
        assertEquals("飞书登录", vo.getConnectionName());
        verify(directorySourceDao).update(source);
    }

    @Test
    void updateSourceCanPauseWithoutTouchingNameOrLink() {
        DirectorySourceDO source = source(7L, "Feishu Corp");
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);

        UpdateDirectorySourceRequest request = new UpdateDirectorySourceRequest();
        request.setEnabled(0);

        service.updateSource(7L, request);

        assertEquals("Feishu Corp", source.getName());
        assertEquals(0, source.getEnabled());
        assertNull(source.getConnectionId());
        verify(federationConnectionDao, never()).findById(any());
    }

    @Test
    void updateSourceCanClearTheLinkedConnection() {
        DirectorySourceDO source = source(7L, "Feishu Corp");
        source.setConnectionId(11L);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);

        UpdateDirectorySourceRequest request = new UpdateDirectorySourceRequest();
        request.setClearConnection(true);

        DirectorySourceVO vo = service.updateSource(7L, request);

        assertNull(source.getConnectionId());
        assertEquals("DIRECTORY", vo.getPurpose());
        verify(federationConnectionDao, never()).findById(any());
    }

    @Test
    void updateSourceRejectsEmptyOrOverlongName() {
        when(directorySourceDao.findById(7L)).thenReturn(source(7L, "Feishu Corp"));

        UpdateDirectorySourceRequest blank = new UpdateDirectorySourceRequest();
        blank.setName("   ");
        BizException blankError =
                assertThrows(BizException.class, () -> service.updateSource(7L, blank));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_NAME_INVALID.getCode(), blankError.getCode());

        UpdateDirectorySourceRequest tooLong = new UpdateDirectorySourceRequest();
        tooLong.setName("x".repeat(129));
        BizException longError =
                assertThrows(BizException.class, () -> service.updateSource(7L, tooLong));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_NAME_INVALID.getCode(), longError.getCode());
    }

    @Test
    void updateSourceRejectsUnsupportedEnabledValue() {
        when(directorySourceDao.findById(7L)).thenReturn(source(7L, "Feishu Corp"));

        UpdateDirectorySourceRequest request = new UpdateDirectorySourceRequest();
        request.setEnabled(2);

        BizException error =
                assertThrows(BizException.class, () -> service.updateSource(7L, request));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_STATUS_INVALID.getCode(), error.getCode());
    }

    @Test
    void updateSourceRejectsUnknownOrAlreadyLinkedConnection() {
        when(directorySourceDao.findById(7L)).thenReturn(source(7L, "Feishu Corp"));
        when(federationConnectionDao.findById(99L)).thenReturn(null);

        UpdateDirectorySourceRequest unknown = new UpdateDirectorySourceRequest();
        unknown.setConnectionId(99L);
        BizException unknownError =
                assertThrows(BizException.class, () -> service.updateSource(7L, unknown));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT.getCode(),
                unknownError.getCode());

        when(federationConnectionDao.findById(12L)).thenReturn(connection(12L, "飞书登录"));
        when(directorySourceDao.findByConnectionId(12L)).thenReturn(source(8L, "Other source"));

        UpdateDirectorySourceRequest taken = new UpdateDirectorySourceRequest();
        taken.setConnectionId(12L);
        BizException takenError =
                assertThrows(BizException.class, () -> service.updateSource(7L, taken));
        assertEquals(
                ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT.getCode(),
                takenError.getCode());
    }

    @Test
    void updateSourceAcceptsTheConnectionItAlreadyUsesWithoutRevalidating() {
        DirectorySourceDO source = source(7L, "Feishu Corp");
        source.setConnectionId(11L);
        when(directorySourceDao.findById(7L)).thenReturn(source);
        when(federationConnectionDao.findById(11L)).thenReturn(connection(11L, "飞书登录"));
        when(directorySourceDao.update(any(DirectorySourceDO.class))).thenReturn(1);

        UpdateDirectorySourceRequest request = new UpdateDirectorySourceRequest();
        request.setConnectionId(11L);

        DirectorySourceVO vo = service.updateSource(7L, request);

        assertEquals(11L, source.getConnectionId());
        assertEquals("飞书登录", vo.getConnectionName());
        verify(directorySourceDao, never()).findByConnectionId(any());
        verify(directorySourceDao).update(source);
    }

    @Test
    void updateSourceRejectsLinkAndClearTogether() {
        when(directorySourceDao.findById(7L)).thenReturn(source(7L, "Feishu Corp"));

        UpdateDirectorySourceRequest request = new UpdateDirectorySourceRequest();
        request.setConnectionId(12L);
        request.setClearConnection(true);

        BizException error =
                assertThrows(BizException.class, () -> service.updateSource(7L, request));
        assertEquals(ErrorCode.FEDERATION_CONFIG_INVALID.getCode(), error.getCode());
    }

    @Test
    void updateMissingSourceIsNotFound() {
        BizException error =
                assertThrows(
                        BizException.class,
                        () -> service.updateSource(404L, new UpdateDirectorySourceRequest()));
        assertEquals(ErrorCode.FEDERATION_DIRECTORY_SOURCE_NOT_FOUND.getCode(), error.getCode());
    }

    private static DirectorySourceDO source(Long id, String name) {
        DirectorySourceDO source = new DirectorySourceDO();
        source.setId(id);
        source.setName(name);
        source.setEnabled(1);
        return source;
    }

    private static FederationConnectionDO connection(Long id, String name) {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(id);
        connection.setName(name);
        return connection;
    }
}
