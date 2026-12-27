package com.aliyun.autowonder.environment;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EnvironmentVariableServiceTest {

    private final EnvironmentVariableDao dao = mock(EnvironmentVariableDao.class);
    private final SecretCrypto secretCrypto = mock(SecretCrypto.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final EnvironmentVariableService service = new EnvironmentVariableService(dao, secretCrypto, audit);

    @Test
    void fullUtf8TextValueSurvivesSecretStorageWithoutPublicReadback() {
        var crypto = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
        var actual = new EnvironmentVariableService(dao, crypto, audit);
        var stored = new java.util.concurrent.atomic.AtomicReference<EnvironmentVariableDO>();
        doAnswer(invocation -> {
            EnvironmentVariableDO row = invocation.getArgument(0);
            row.setId(9L);
            stored.set(row);
            return 1;
        }).when(dao).insert(any());
        when(dao.findActiveById(41L, 9L)).thenAnswer(invocation -> stored.get());
        String value = "密".repeat(21845);
        var view = actual.create(41L, 7L, new CreateEnvironmentVariableRequest("API_TOKEN", value, null));
        assertEquals("**", view.getValue());
        assertNull(stored.get().getPlainValue());
        String encrypted = stored.get().getCredentialRef();
        assertTrue(encrypted.startsWith("enc:v1:") && encrypted.length() > 65535);
        assertEquals(value, crypto.decrypt(encrypted));
    }

    @Test
    void createEncryptsValueAndScopesRecordToTenant() throws Exception {
        when(secretCrypto.encrypt("plain-secret")).thenReturn("kc:v1:opaque");
        when(dao.findActiveByNameIgnoreCase(41L, "API_TOKEN")).thenReturn(null);
        doAnswer(invocation -> {
            EnvironmentVariableDO row = invocation.getArgument(0);
            row.setId(9L);
            row.setVersion(0);
            return 1;
        }).when(dao).insert(any());
        when(dao.findActiveById(41L, 9L))
                .thenReturn(row(9L, 41L, "API_TOKEN", "kc:v1:opaque", 0));

        EnvironmentVariableVO result = service.create(41L, 7L,
                new CreateEnvironmentVariableRequest("API_TOKEN", "plain-secret", "token"));

        EnvironmentVariableDO inserted = captureInserted();
        assertEquals(41L, inserted.getTenantId());
        assertEquals(7L, inserted.getCreatorId());
        assertEquals("kc:v1:opaque", inserted.getCredentialRef());
        assertEquals("SECRET", inserted.getValueType());
        assertNull(inserted.getPlainValue());
        assertEquals("**", result.getValue());
        assertEquals("SECRET", result.getValueType());
        assertEquals(0, result.getOnlineMountCount().intValue());
        assertEquals(0, result.getDraftMountCount().intValue());
        String json = new ObjectMapper().writeValueAsString(result);
        assertFalse(json.contains("plain-secret"));
        assertFalse(json.contains("kc:v1:opaque"));
        assertFalse(json.contains("credentialRef"));
    }

    @Test
    void listAlwaysReturnsFixedMaskWithoutDecrypting() {
        EnvironmentVariableDO first = row(1L, 41L, "SHORT", "kc:a", 0);
        EnvironmentVariableDO second = row(2L, 41L, "LONG", "kc:long-ciphertext", 0);
        when(dao.listActive(41L)).thenReturn(List.of(first, second));

        List<EnvironmentVariableVO> result = service.list(41L);

        assertEquals(List.of("**", "**"), result.stream().map(EnvironmentVariableVO::getValue).toList());
        assertEquals(List.of("SECRET", "SECRET"), result.stream().map(EnvironmentVariableVO::getValueType).toList());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void listReturnsPlainValueForPlainRowsWithoutDecryptingAnyRow() {
        EnvironmentVariableDO plain = row(1L, 41L, "UI_THEME", "", 0);
        plain.setValueType("PLAIN");
        plain.setPlainValue("dark");
        EnvironmentVariableDO secret = row(2L, 41L, "TOKEN", "kc:a", 0);
        secret.setValueType("SECRET");
        secret.setPlainValue("must-not-leak");
        when(dao.listActive(41L)).thenReturn(List.of(plain, secret));

        List<EnvironmentVariableVO> result = service.list(41L);

        assertEquals("dark", result.get(0).getValue());
        assertEquals("PLAIN", result.get(0).getValueType());
        assertEquals("**", result.get(1).getValue());
        assertEquals("SECRET", result.get(1).getValueType());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void createPlainVariableStoresPlaintextWithoutEncrypting() {
        when(dao.findActiveByNameIgnoreCase(41L, "PUBLIC_BASE_URL")).thenReturn(null);
        doAnswer(invocation -> {
            invocation.<EnvironmentVariableDO>getArgument(0).setId(21L);
            return 1;
        }).when(dao).insert(any());
        EnvironmentVariableDO persisted = row(21L, 41L, "PUBLIC_BASE_URL", "", 0);
        persisted.setValueType("PLAIN");
        persisted.setPlainValue("https://example.test");
        when(dao.findActiveById(41L, 21L)).thenReturn(persisted);

        EnvironmentVariableVO result = service.create(41L, 7L, new CreateEnvironmentVariableRequest(
                "PUBLIC_BASE_URL", "https://example.test", null, null, " plain "));

        EnvironmentVariableDO inserted = captureInserted();
        assertEquals("PLAIN", inserted.getValueType());
        assertEquals("https://example.test", inserted.getPlainValue());
        assertEquals("", inserted.getCredentialRef());
        assertEquals("https://example.test", result.getValue());
        assertEquals("PLAIN", result.getValueType());
        verify(secretCrypto, never()).encrypt(anyString());
        var captor = org.mockito.ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(audit).recordRequired(captor.capture());
        String detail = captor.getValue().getDetail().toString();
        assertFalse(detail.contains("https://example.test"));
        assertEquals("PLAIN", captor.getValue().getDetail().get("valueType"));
    }

    @Test
    void rejectsUnknownValueTypeBeforeEncryptingOrPersisting() {
        BizException error = assertThrows(BizException.class, () -> service.create(41L, 7L,
                new CreateEnvironmentVariableRequest("TOKEN", "v", null, null, "PUBLIC")));

        assertEquals("10001", error.getCode());
        verify(secretCrypto, never()).encrypt(anyString());
        verify(dao, never()).insert(any());
    }

    @Test
    void rejectsUnknownValueTypeOnUpdateWithoutWriting() {
        when(dao.findActiveById(41L, 9L)).thenReturn(row(9L, 41L, "TOKEN", "kc:old", 3));

        BizException error = assertThrows(BizException.class, () -> service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, false, null, "OTHER")));

        assertEquals("10001", error.getCode());
        verify(dao, never()).updateMetadata(anyLong(), anyLong(), any(), any(), anyLong(), any());
        verify(dao, never()).updateValue(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong(), anyInt());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void switchingSecretToPlainWithoutReplacementValueIsRejectedBeforeAnyRead() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:stored", 3);
        when(dao.findActiveById(41L, 9L)).thenReturn(current);

        BizException error = assertThrows(BizException.class, () -> service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, false, null, "PLAIN")));

        assertEquals("10001", error.getCode());
        verifyNoInteractions(secretCrypto);
        verify(dao, never()).updateValue(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong(), anyInt());
        verify(dao, never()).updateMetadata(anyLong(), anyLong(), any(), any(), anyLong(), any());
    }

    @Test
    void switchingSecretToPlainWithBlankReplacementValueIsRejectedBeforeAnyRead() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:stored", 3);
        when(dao.findActiveById(41L, 9L)).thenReturn(current);

        BizException error = assertThrows(BizException.class, () -> service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, true, "   ", "PLAIN")));

        assertEquals("10001", error.getCode());
        verifyNoInteractions(secretCrypto);
        verify(dao, never()).updateValue(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong(), anyInt());
    }

    @Test
    void switchingSecretToPlainStoresOnlyTheNewValueWithoutDecryptingOldCiphertext() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:stored", 3);
        EnvironmentVariableDO persisted = row(9L, 41L, "TOKEN", "", 4);
        persisted.setValueType("PLAIN");
        persisted.setPlainValue("new-plain");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(dao.updateValue(41L, 9L, "TOKEN", null, "PLAIN", "", "new-plain", 7L, 3))
                .thenReturn(1);

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, true, "new-plain", "PLAIN"));

        assertEquals("PLAIN", result.getValueType());
        assertEquals("new-plain", result.getValue());
        verify(secretCrypto, never()).decrypt(anyString());
        verify(secretCrypto, never()).encrypt(anyString());
    }

    @Test
    void switchingPlainToSecretEncryptsStoredPlaintextAndDropsPlainRepresentation() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "", 3);
        current.setValueType("PLAIN");
        current.setPlainValue("visible-value");
        EnvironmentVariableDO persisted = row(9L, 41L, "TOKEN", "kc:new", 4);
        persisted.setValueType("SECRET");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(secretCrypto.encrypt("visible-value")).thenReturn("kc:new");
        when(dao.updateValue(41L, 9L, "TOKEN", null, "SECRET", "kc:new", null, 7L, 3))
                .thenReturn(1);

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, false, null, "SECRET"));

        assertEquals("SECRET", result.getValueType());
        assertEquals("**", result.getValue());
        verify(secretCrypto).encrypt("visible-value");
        verify(secretCrypto, never()).decrypt(anyString());
    }

    @Test
    void replacingPlainValueStoresNewPlaintextWithoutEncryption() {
        EnvironmentVariableDO current = row(9L, 41L, "THEME", "", 3);
        current.setValueType("PLAIN");
        current.setPlainValue("dark");
        EnvironmentVariableDO persisted = row(9L, 41L, "THEME", "", 4);
        persisted.setValueType("PLAIN");
        persisted.setPlainValue("light");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(dao.updateValue(41L, 9L, "THEME", null, "PLAIN", "", "light", 7L, 3)).thenReturn(1);

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("THEME", null, true, "light", "PLAIN"));

        assertEquals("light", result.getValue());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void updateWithoutValueTypeKeepsExistingPlainTypeAndMetadataOnlyPath() {
        EnvironmentVariableDO current = row(9L, 41L, "THEME", "", 3);
        current.setValueType("PLAIN");
        current.setPlainValue("dark");
        EnvironmentVariableDO persisted = row(9L, 41L, "THEME_RENAMED", "", 4);
        persisted.setValueType("PLAIN");
        persisted.setPlainValue("dark");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(dao.findActiveByNameIgnoreCase(41L, "THEME_RENAMED")).thenReturn(null);
        when(dao.updateMetadata(41L, 9L, "THEME_RENAMED", null, 7L, 3)).thenReturn(1);

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("THEME_RENAMED", null, false, null));

        assertEquals("PLAIN", result.getValueType());
        assertEquals("dark", result.getValue());
        verify(dao, never()).updateValue(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong(), anyInt());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void switchingSecretToPlainWithNewValueIgnoresUnreadableOldCiphertext() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:broken", 3);
        EnvironmentVariableDO persisted = row(9L, 41L, "TOKEN", "", 4);
        persisted.setValueType("PLAIN");
        persisted.setPlainValue("fresh");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(dao.updateValue(41L, 9L, "TOKEN", null, "PLAIN", "", "fresh", 7L, 3)).thenReturn(1);

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, true, "fresh", "PLAIN"));

        assertEquals("fresh", result.getValue());
        verify(secretCrypto, never()).decrypt(anyString());
    }

    @Test
    void switchingSecretToPlainWithMissingValueIsRejectedBeforeAnyRead() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:empty", 3);
        when(dao.findActiveById(41L, 9L)).thenReturn(current);

        BizException error = assertThrows(BizException.class, () -> service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, true, null, "PLAIN")));

        assertEquals("10001", error.getCode());
        verifyNoInteractions(secretCrypto);
        verify(dao, never()).updateValue(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong(), anyInt());
    }

    @Test
    void plainRowWithoutStoredValueFailsConversionBeforeWriting() {
        EnvironmentVariableDO current = row(9L, 41L, "THEME", "", 3);
        current.setValueType("PLAIN");
        when(dao.findActiveById(41L, 9L)).thenReturn(current);

        BizException error = assertThrows(BizException.class, () -> service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("THEME", null, false, null, "SECRET")));

        assertEquals("10000", error.getCode());
        verifyNoInteractions(secretCrypto);
        verify(dao, never()).updateValue(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong(), anyInt());
    }

    @Test
    void listMapsMountCountsAndFallsBackToZeroForLegacyRows() {
        EnvironmentVariableDO mounted = row(1L, 41L, "ONLINE", "kc:a", 0);
        mounted.setOnlineMountCount(2);
        mounted.setDraftMountCount(0);
        EnvironmentVariableDO draft = row(2L, 41L, "DRAFT", "kc:b", 0);
        draft.setOnlineMountCount(0);
        draft.setDraftMountCount(1);
        EnvironmentVariableDO legacy = row(3L, 41L, "LEGACY", "kc:c", 0);
        when(dao.listActive(41L)).thenReturn(List.of(mounted, draft, legacy));

        List<EnvironmentVariableVO> result = service.list(41L);

        assertEquals(2, result.get(0).getOnlineMountCount().intValue());
        assertEquals(0, result.get(0).getDraftMountCount().intValue());
        assertEquals(0, result.get(1).getOnlineMountCount().intValue());
        assertEquals(1, result.get(1).getDraftMountCount().intValue());
        assertEquals(0, result.get(2).getOnlineMountCount().intValue());
        assertEquals(0, result.get(2).getDraftMountCount().intValue());
    }

    @Test
    void updateReturnsLiveMountCounts() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:existing", 3);
        EnvironmentVariableDO persisted = row(9L, 41L, "TOKEN", "kc:existing", 4);
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(dao.updateMetadata(41L, 9L, "TOKEN", null, 7L, 3)).thenReturn(1);
        EnvironmentVariableDO mounts = new EnvironmentVariableDO();
        mounts.setOnlineMountCount(3);
        mounts.setDraftMountCount(1);
        when(dao.countMounts(41L, 9L)).thenReturn(List.of(mounts));

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, false, null));

        assertEquals(3, result.getOnlineMountCount().intValue());
        assertEquals(1, result.getDraftMountCount().intValue());
        verify(dao).countMounts(41L, 9L);
    }

    @Test
    void updateFallsBackToZeroMountCountsWhenNoRowIsReturned() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:existing", 3);
        EnvironmentVariableDO persisted = row(9L, 41L, "TOKEN", "kc:existing", 4);
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(dao.updateMetadata(41L, 9L, "TOKEN", null, 7L, 3)).thenReturn(1);
        when(dao.countMounts(41L, 9L)).thenReturn(List.of());

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, false, null));

        assertEquals(0, result.getOnlineMountCount().intValue());
        assertEquals(0, result.getDraftMountCount().intValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1TOKEN", "HAS-DASH", "WITH SPACE", ""})
    void rejectsInvalidNames(String name) {
        BizException error = assertThrows(BizException.class,
                () -> service.create(41L, 7L, new CreateEnvironmentVariableRequest(name, "v", null)));
        assertEquals("33002", error.getCode());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void rejectsNamesLongerThan128BeforeEncryptionOrPersistence() {
        BizException error = assertThrows(BizException.class, () -> service.create(41L, 7L,
                new CreateEnvironmentVariableRequest("A".repeat(129), "v", null)));

        assertEquals("33002", error.getCode());
        verifyNoInteractions(secretCrypto);
        verify(dao, never()).insert(any());
    }

    @Test
    void createReturnsTimestampsReadBackFromPersistedRow() {
        Date created = new Date(5_000);
        Date modified = new Date(6_000);
        when(secretCrypto.encrypt("value")).thenReturn("kc:ref");
        when(dao.findActiveByNameIgnoreCase(41L, "TOKEN")).thenReturn(null);
        doAnswer(invocation -> {
            invocation.<EnvironmentVariableDO>getArgument(0).setId(9L);
            return 1;
        }).when(dao).insert(any());
        EnvironmentVariableDO persisted = row(9L, 41L, "TOKEN", "kc:ref", 0);
        persisted.setGmtCreate(created);
        persisted.setGmtModified(modified);
        when(dao.findActiveById(41L, 9L)).thenReturn(persisted);

        EnvironmentVariableVO result = service.create(41L, 7L,
                new CreateEnvironmentVariableRequest("TOKEN", "value", null));

        assertEquals(created, result.getGmtCreate());
        assertEquals(modified, result.getGmtModified());
        verify(dao).findActiveById(41L, 9L);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "AUTOWONDER_TOKEN", "autowonder_internal",
            "CODEX_HOME", "codex_home",
            "CLAUDE_CONFIG_DIR", "claude_config_dir",
            "QODER_CONFIG_DIR", "qoder_config_dir",
            "QODERCN_CONFIG_DIR", "qodercn_config_dir",
            "QODER_INTEGRATION_ID", "qoder_integration_id",
            "QODER_HOST_SERVICE_NAME", "qoder_host_service_name"
    })
    void rejectsReservedNamesCaseInsensitively(String name) {
        BizException error = assertThrows(BizException.class,
                () -> service.create(41L, 7L, new CreateEnvironmentVariableRequest(name, "v", null)));
        assertEquals("33003", error.getCode());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void rejectsCaseInsensitiveConflict() {
        when(dao.findActiveByNameIgnoreCase(41L, "token"))
                .thenReturn(row(5L, 41L, "TOKEN", "kc:r", 0));

        BizException error = assertThrows(BizException.class,
                () -> service.create(41L, 7L,
                        new CreateEnvironmentVariableRequest("token", "v", null)));

        assertEquals("33004", error.getCode());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void metadataOnlyUpdateNeverReadsOrReencryptsValue() {
        EnvironmentVariableDO current = row(9L, 41L, "OLD", "kc:existing", 3);
        when(dao.findActiveById(41L, 9L)).thenReturn(current);
        when(dao.findActiveByNameIgnoreCase(41L, "RENAMED")).thenReturn(null);
        when(dao.updateMetadata(41L, 9L, "RENAMED", "new description", 7L, 3)).thenReturn(1);

        service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("RENAMED", "new description", false, null));

        verify(dao).updateMetadata(41L, 9L, "RENAMED", "new description", 7L, 3);
        verify(dao, never()).updateValue(anyLong(), anyLong(), anyString(), any(), anyString(),
                anyString(), any(), anyLong(), anyInt());
        verifyNoInteractions(secretCrypto);
    }

    @Test
    void explicitValueUpdateEncryptsEvenAnEmptyValue() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:existing", 3);
        when(dao.findActiveById(41L, 9L)).thenReturn(current);
        when(secretCrypto.encrypt("")).thenReturn("kc:empty");
        when(dao.updateValue(41L, 9L, "TOKEN", null, "SECRET", "kc:empty", null, 7L, 3)).thenReturn(1);

        service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, true, ""));

        verify(secretCrypto).encrypt("");
        verify(dao).updateValue(41L, 9L, "TOKEN", null, "SECRET", "kc:empty", null, 7L, 3);
    }

    @Test
    void updateReturnsTimestampAndVersionReadBackFromPersistedRow() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:existing", 3);
        EnvironmentVariableDO persisted = row(9L, 41L, "RENAMED", "kc:existing", 4);
        persisted.setGmtModified(new Date(9_000));
        when(dao.findActiveById(41L, 9L)).thenReturn(current, persisted);
        when(dao.findActiveByNameIgnoreCase(41L, "RENAMED")).thenReturn(null);
        when(dao.updateMetadata(41L, 9L, "RENAMED", null, 7L, 3)).thenReturn(1);

        EnvironmentVariableVO result = service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("RENAMED", null, false, null));

        assertEquals(new Date(9_000), result.getGmtModified());
        assertEquals(4, result.getVersion());
        verify(dao, times(2)).findActiveById(41L, 9L);
    }

    @Test
    void deleteReportsOnlyActiveOnlineOrEditingReferences() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:existing", 3);
        when(dao.findActiveByIdForUpdate(41L, 9L)).thenReturn(current);
        when(dao.listActiveReferences(41L, 9L)).thenReturn(List.of(
                new EnvironmentVariableReference(12L, "Reviewer", 22L, 4, "ONLINE"),
                new EnvironmentVariableReference(13L, "Builder", 23L, 5, "EDITING")));

        BizException error = assertThrows(BizException.class, () -> service.delete(41L, 7L, 9L));

        assertEquals("33005", error.getCode());
        assertTrue(error.getMessage().contains("Reviewer(#12) 在线版本 v4"));
        assertTrue(error.getMessage().contains("Builder(#13) 编辑草稿 v5"));
        verify(dao, never()).softDelete(anyLong(), anyLong(), anyInt(), anyLong());
    }

    @Test
    void deleteUsesTenantAndOptimisticVersion() {
        EnvironmentVariableDO locked = row(9L, 41L, "TOKEN", "kc:r", 3);
        when(dao.findActiveByIdForUpdate(41L, 9L)).thenReturn(locked);
        when(dao.listActiveReferences(41L, 9L)).thenReturn(List.of());
        when(dao.softDelete(41L, 9L, 3, 7L)).thenReturn(1);

        service.delete(41L, 7L, 9L);

        verify(dao).findActiveByIdForUpdate(41L, 9L);
        verify(dao, never()).findActiveById(anyLong(), anyLong());
        verify(dao).softDelete(41L, 9L, 3, 7L);
    }

    @Test
    void updateAndDeleteSurfaceOptimisticLockConflicts() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:r", 3);
        when(dao.findActiveById(41L, 9L)).thenReturn(current);
        when(dao.updateMetadata(41L, 9L, "TOKEN", null, 7L, 3)).thenReturn(0);
        BizException updateError = assertThrows(BizException.class, () -> service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", null, false, null)));
        assertEquals("33006", updateError.getCode());

        when(dao.findActiveByIdForUpdate(41L, 9L)).thenReturn(current);
        when(dao.listActiveReferences(41L, 9L)).thenReturn(List.of());
        when(dao.softDelete(41L, 9L, 3, 7L)).thenReturn(0);
        BizException deleteError = assertThrows(BizException.class, () -> service.delete(41L, 7L, 9L));
        assertEquals("33006", deleteError.getCode());
    }

    @Test
    void updateTranslatesDatabaseNameRaceToBusinessConflict() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:r", 3);
        when(dao.findActiveById(41L, 9L)).thenReturn(current);
        when(dao.findActiveByNameIgnoreCase(41L, "RENAMED")).thenReturn(null);
        when(dao.updateMetadata(41L, 9L, "RENAMED", null, 7L, 3))
                .thenThrow(new DuplicateKeyException("race"));

        BizException error = assertThrows(BizException.class, () -> service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("RENAMED", null, false, null)));

        assertEquals("33004", error.getCode());
    }

    @Test
    void listQueryDoesNotFetchCredentialReferences() throws Exception {
        String xml = Files.readString(Path.of("src/main/resources/mapping/EnvironmentVariableDao.xml"));
        int start = xml.indexOf("<select id=\"listActive\"");
        int end = xml.indexOf("</select>", start);
        String listStatement = xml.substring(start, end);

        assertFalse(listStatement.contains("credential_ref"));
    }

    @Test
    void lockedLookupIsTenantScopedAndUsesForUpdate() throws Exception {
        String xml = Files.readString(Path.of("src/main/resources/mapping/EnvironmentVariableDao.xml"));
        int start = xml.indexOf("<select id=\"findActiveByIdForUpdate\"");
        int end = xml.indexOf("</select>", start);

        assertTrue(start >= 0, "locked lookup mapper statement is required");
        String statement = xml.substring(start, end);
        assertTrue(statement.contains("tenant_id = #{tenantId}"));
        assertTrue(statement.contains("id = #{id}"));
        assertTrue(statement.contains("FOR UPDATE"));
    }

    @Test
    void createAuditMetadataDoesNotContainSensitiveValues() {
        when(secretCrypto.encrypt("plain-secret")).thenReturn("kc:v1:opaque");
        when(dao.findActiveByNameIgnoreCase(41L, "API_TOKEN")).thenReturn(null);
        doAnswer(invocation -> {
            EnvironmentVariableDO row = invocation.getArgument(0);
            row.setId(9L);
            return 1;
        }).when(dao).insert(any());
        when(dao.findActiveById(41L, 9L))
                .thenReturn(row(9L, 41L, "API_TOKEN", "kc:v1:opaque", 0));
        service.create(41L, 7L,
                new CreateEnvironmentVariableRequest("API_TOKEN", "plain-secret", null));

        var captor = org.mockito.ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(audit).recordRequired(captor.capture());
        assertEquals("CREATE", captor.getValue().getAction());
        String detail = captor.getValue().getDetail().toString();
        assertFalse(detail.contains("plain-secret"));
        assertFalse(detail.contains("kc:v1:opaque"));
    }

    private EnvironmentVariableDO captureInserted() {
        var captor = org.mockito.ArgumentCaptor.forClass(EnvironmentVariableDO.class);
        verify(dao).insert(captor.capture());
        return captor.getValue();
    }

    private static EnvironmentVariableDO row(long id, long tenantId, String name, String ref, int version) {
        EnvironmentVariableDO row = new EnvironmentVariableDO();
        row.setId(id);
        row.setTenantId(tenantId);
        row.setName(name);
        row.setCredentialRef(ref);
        row.setVersion(version);
        row.setGmtModified(new Date(1234));
        return row;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"choice,updateValue 参数必须显式提供,The updateValue parameter must be provided explicitly",
        "description,环境变量说明不能超过512个字符,Environment variable descriptions cannot exceed 512 characters"})
    void ownedMetadataValidationPreservesOrderRawAndHttp400(String branch,String raw,String en) {
        when(dao.findActiveById(41L,9L)).thenReturn(row(9L,41L,"TOKEN","kc:raw",3));
        var error=assertThrows(BizException.class,()->service.update(41L,7L,9L,
            new UpdateEnvironmentVariableRequest("TOKEN",branch.equals("description")?"x".repeat(513):null,branch.equals("choice")?null:false,null)));
        assertEquals(raw,error.getMessage()); assertEquals(raw,error.getLocalizedMessage()); assertEquals("10001",error.getCode());
        assertEquals(BizException.class,error.getClass()); assertNull(error.getCause()); verifyNoInteractions(secretCrypto,audit);
        verify(dao,never()).updateMetadata(anyLong(),anyLong(),any(),any(),anyLong(),any());
        try {for(var locale:List.of(java.util.Locale.CHINA,java.util.Locale.US)) {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(locale);
            var response=new com.aliyun.autowonder.common.web.GlobalExceptionHandler().handleBiz(error);
            assertEquals(400,response.getStatusCodeValue());assertEquals(locale.equals(java.util.Locale.US)?en:raw,response.getBody().getMessage());
        }} finally {org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();}
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"zh","en"})
    void deletionReferencesRenderSourceKindsAndFallbackOnlyWithOpaqueIdsAndRawNames(String language) {
        when(dao.findActiveByIdForUpdate(41L,9L)).thenReturn(row(9L,41L,"TOKEN","kc:sensitive",3));
        var refs=List.of(new EnvironmentVariableReference(1234567890123L,"数字员工",22L,1234,"ONLINE"),
                new EnvironmentVariableReference(1234L,"<b>O'Brien {0}</b>",23L,null,"EDITING"),
                new EnvironmentVariableReference(null," ",24L,null,"unknown"),
                new EnvironmentVariableReference(99L,null,25L,4,null));
        when(dao.listActiveReferences(41L,9L)).thenReturn(refs);
        org.springframework.context.i18n.LocaleContextHolder.setLocale(language.equals("en")?java.util.Locale.US:java.util.Locale.CHINA);
        var error=assertThrows(BizException.class,()->service.delete(41L,7L,9L));
        String detail="数字员工(#1234567890123) 在线版本 v1234；<b>O'Brien {0}</b>(#1234) 编辑草稿；数字员工(#null) 编辑草稿；数字员工(#99) 编辑草稿 v4";
        String raw="环境变量仍被数字员工引用,无法删除:"+detail+"。请先在对应草稿解除挂载并发布后再删除。";
        assertEquals(raw,error.getMessage());assertEquals(raw,error.getLocalizedMessage());assertEquals("33005",error.getCode());
        assertEquals(BizException.class,error.getClass());assertNull(error.getCause());verifyNoInteractions(secretCrypto,audit);
        verify(dao,never()).softDelete(anyLong(),anyLong(),anyInt(),anyLong());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(language.equals("en")?java.util.Locale.US:java.util.Locale.CHINA);
        try {
            var response=new com.aliyun.autowonder.common.web.GlobalExceptionHandler().handleBiz(error);
            assertEquals(200,response.getStatusCodeValue());assertEquals("33005",response.getBody().getCode());
            assertEquals(language.equals("en")?"The environment variable is still referenced by Agents and cannot be deleted: 数字员工(#1234567890123) online version v1234; <b>O'Brien {0}</b>(#1234) editing draft; Agent(#null) editing draft; Agent(#99) editing draft v4. Unmount it from the corresponding drafts and publish them before deleting it.":raw,response.getBody().getMessage());
            assertEquals(" ",refs.get(2).getAgentName());assertNull(refs.get(3).getRefType());
        } finally {org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();}
    }

    @Test
    void createRecordsRegisteredPresetDescriptionKey() {
        when(secretCrypto.encrypt("pat")).thenReturn("kc:pat");
        when(dao.findActiveByNameIgnoreCase(41L, "QODER_PERSONAL_ACCESS_TOKEN")).thenReturn(null);
        doAnswer(invocation -> {
            EnvironmentVariableDO inserted = invocation.getArgument(0);
            inserted.setId(9L);
            return 1;
        }).when(dao).insert(any());
        EnvironmentVariableDO persisted = row(9L, 41L, "QODER_PERSONAL_ACCESS_TOKEN", "kc:pat", 0);
        persisted.setDescription("Qoder 密钥 PAT");
        persisted.setDescriptionLabelKey("envPreset.qoder");
        when(dao.findActiveById(41L, 9L)).thenReturn(persisted);

        EnvironmentVariableVO result = service.create(41L, 7L, new CreateEnvironmentVariableRequest(
                "QODER_PERSONAL_ACCESS_TOKEN", "pat", "Qoder 密钥 PAT", "qoder"));

        assertEquals("envPreset.qoder", captureInserted().getDescriptionLabelKey());
        assertEquals("envPreset.qoder", result.getDescriptionLabelKey());
        assertEquals("Qoder 密钥 PAT", result.getDescription());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"unknown,QODER_PERSONAL_ACCESS_TOKEN", "qoder,CUSTOM_TOKEN"})
    void createIgnoresUnregisteredPresetOrMismatchedName(String presetKey, String name) {
        when(dao.findActiveByNameIgnoreCase(41L, name)).thenReturn(null);
        doAnswer(invocation -> {
            EnvironmentVariableDO inserted = invocation.getArgument(0);
            inserted.setId(9L);
            return 1;
        }).when(dao).insert(any());
        when(dao.findActiveById(41L, 9L)).thenReturn(row(9L, 41L, name, "kc:x", 0));

        EnvironmentVariableVO result = service.create(41L, 7L,
                new CreateEnvironmentVariableRequest(name, "v", "描述", presetKey));

        assertNull(captureInserted().getDescriptionLabelKey());
        assertNull(result.getDescriptionLabelKey());
    }

    @Test
    void editingDescriptionClearsPresetDescriptionKey() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:x", 3);
        current.setDescription("old description");
        current.setDescriptionLabelKey("envPreset.qoder");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, current);
        when(dao.updateMetadata(41L, 9L, "TOKEN", "new description", 7L, 3)).thenReturn(1);

        service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", "new description", false, null));

        verify(dao).updateDescriptionLabelKey(41L, 9L, null);
    }

    @Test
    void renamingVariableClearsPresetDescriptionKey() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:x", 3);
        current.setDescription("preset description");
        current.setDescriptionLabelKey("envPreset.qoder");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, current);
        when(dao.updateMetadata(41L, 9L, "RENAMED", "preset description", 7L, 3)).thenReturn(1);

        service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("RENAMED", "preset description", false, null));

        verify(dao).updateDescriptionLabelKey(41L, 9L, null);
    }

    @Test
    void valueOnlyUpdateKeepsPresetDescriptionKey() {
        EnvironmentVariableDO current = row(9L, 41L, "TOKEN", "kc:old", 3);
        current.setDescription("preset description");
        current.setDescriptionLabelKey("envPreset.qoder");
        when(dao.findActiveById(41L, 9L)).thenReturn(current, current);
        when(secretCrypto.encrypt("new-secret")).thenReturn("kc:new");
        when(dao.updateValue(41L, 9L, "TOKEN", "preset description", "SECRET", "kc:new", null, 7L, 3)).thenReturn(1);

        service.update(41L, 7L, 9L,
                new UpdateEnvironmentVariableRequest("TOKEN", "preset description", true, "new-secret"));

        verify(dao).updateDescriptionLabelKey(41L, 9L, "envPreset.qoder");
    }

}
