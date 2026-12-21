package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.dto.DirectoryConfigurationRequest;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.security.crypto.SecretCrypto;

import org.junit.jupiter.api.Test;

import java.util.*;

class DirectoryConfigurationServiceTest {
    @Test
    void directoryCredentialRoundTripsThroughTheProductionEnvelopeWithoutPublicReadback() {
        var dao = mock(DirectoryWriteDao.class);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("SCIM");
        source.setEnabled(0);
        var row = row();
        when(dao.lockSource(1L)).thenReturn(source);
        when(dao.configuration(1L)).thenReturn(row);
        var crypto = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
        var service = new DirectoryConfigurationService(dao, mock(DirectorySourceService.class),
                mock(FederationConnectionDao.class), crypto, new DirectoryMappingService());
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        String value = "目录密钥".repeat(5000);
        request.setCredential(value);
        var view = service.save(1L, request);
        assertEquals(true, view.get("credentialConfigured"));
        assertTrue(row.getCredentialRef().startsWith("enc:v1:"));
        assertTrue(row.getCredentialRef().length() > 65535);
        assertFalse(view.toString().contains(value) || view.toString().contains(row.getCredentialRef()));
        assertEquals(value, service.secret(row));
        verify(dao).saveConfigurationHistory(row);
    }

    @Test
    void readNeverExposesSecretAndStaleWriteIsRejected() {
        var dao = mock(DirectoryWriteDao.class);
        var sources = mock(DirectorySourceService.class);
        var keys = mock(SecretCrypto.class);
        var row = row();
        row.setCredentialRef("encrypted-secret-reference");
        when(dao.configuration(1L)).thenReturn(row);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("SCIM");
        when(dao.lockSource(1L)).thenReturn(source);
        var service =
                new DirectoryConfigurationService(
                        dao,
                        sources,
                        mock(FederationConnectionDao.class),
                        keys,
                        new DirectoryMappingService());
        var view = service.current(1L);
        assertEquals(true, view.get("credentialConfigured"));
        assertFalse(view.toString().contains("encrypted-secret-reference"));
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(1L);
        request.setCredential("replacement");
        assertThrows(RuntimeException.class, () -> service.save(1L, request));
        verify(keys, never()).encrypt(anyString());
    }

    @Test
    void credentialRevocationInvalidatesCheckAndPreservesHistoryAsNewVersion() {
        var dao = mock(DirectoryWriteDao.class);
        var sources = mock(DirectorySourceService.class);
        var keys = mock(SecretCrypto.class);
        var row = row();
        row.setCredentialRef("encrypted");
        when(dao.configuration(1L)).thenReturn(row);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("SCIM");
        source.setEnabled(0);
        when(dao.lockSource(1L)).thenReturn(source);
        var service =
                new DirectoryConfigurationService(
                        dao,
                        sources,
                        mock(FederationConnectionDao.class),
                        keys,
                        new DirectoryMappingService());
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        request.setClearCredential(true);
        var view = service.save(1L, request);
        assertEquals(3L, view.get("version"));
        assertNull(view.get("checkedVersion"));
        assertEquals(false, view.get("credentialConfigured"));
        verify(dao).saveConfigurationHistory(row);
    }

    @Test
    void credentialsCannotBeHiddenInReadableConfig() {
        var dao = mock(DirectoryWriteDao.class);
        var source = new DirectorySourceDO();
        source.setSourceType("SCIM");
        when(dao.lockSource(1L)).thenReturn(source);
        when(dao.configuration(1L)).thenReturn(row());
        var service =
                new DirectoryConfigurationService(
                        dao,
                        mock(DirectorySourceService.class),
                        mock(FederationConnectionDao.class),
                        mock(SecretCrypto.class),
                        new DirectoryMappingService());
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        request.setConfig(Map.of("secret", "must-not-persist"));
        assertThrows(RuntimeException.class, () -> service.save(1L, request));
        verify(dao, never()).saveConfiguration(any());
    }

    private DirectoryConfigurationDO row() {
        var row = new DirectoryConfigurationDO();
        row.setSourceId(1L);
        row.setVersion(2L);
        row.setCheckedVersion(2L);
        row.setConfigJson("{}");
        row.setMappingsJson("[{\"target\":\"externalId\",\"sourcePath\":\"id\"}]");
        return row;
    }
}
