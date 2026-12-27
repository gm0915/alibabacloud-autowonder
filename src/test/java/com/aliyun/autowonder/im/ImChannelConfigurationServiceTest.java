package com.aliyun.autowonder.im;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.im.dto.ImBotUpdate;
import com.aliyun.autowonder.im.dto.ImChannelConfigVO;
import com.aliyun.autowonder.im.dto.ImChannelImpactVO;
import com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest;
import com.aliyun.autowonder.im.dto.UpdateImChannelConfigRequest;
import com.aliyun.autowonder.integration.dingtalk.DingtalkRobotBindingDao;
import com.aliyun.autowonder.integration.feishu.FeishuBindingDao;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImChannelConfigurationServiceTest {

    private final PlatformImChannelConfigDao configDao = mock(PlatformImChannelConfigDao.class);
    private final ImChannelSettingsDao settingsDao = mock(ImChannelSettingsDao.class);
    private final SecretCrypto secretCrypto = mock(SecretCrypto.class);
    private final FeishuBindingDao feishuBindings = mock(FeishuBindingDao.class);
    private final DingtalkRobotBindingDao dingtalkBindings = mock(DingtalkRobotBindingDao.class);
    private final ObjectMapper json = new ObjectMapper();
    private final PlatformImChannelConfigService service = service();

    private PlatformImChannelConfigService service() {
        PlatformImChannelConfigService result =
                new PlatformImChannelConfigService(configDao, secretCrypto, json);
        result.setChannelSettingsStore(settingsDao, feishuBindings, dingtalkBindings);
        return result;
    }

    private PlatformImChannelConfigService guardedService(ImChannelIdentityGuard guard) {
        PlatformImChannelConfigService result =
                new PlatformImChannelConfigService(configDao, secretCrypto, json, guard);
        result.setChannelSettingsStore(settingsDao, feishuBindings, dingtalkBindings);
        return result;
    }

    @BeforeEach
    void setUp() {
        when(secretCrypto.encrypt(anyString()))
                .thenAnswer(invocation -> "kms://" + invocation.getArgument(0));
        when(configDao.selectedProvider()).thenReturn("FEISHU");
    }

    @Test
    void legacyRowsReadAsSplitAndKeepTheirIdsWithoutWriting() {
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_group",
                null, "kms://group", 1, 4);
        group.setSubscriptionMode("LONG_CONNECTION");
        when(settingsDao.find("FEISHU")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);

        ImChannelConfigVO vo = service.configuration("FEISHU");

        assertEquals("SPLIT", vo.getRobotMode());
        assertEquals("LONG_CONNECTION", vo.getSubscriptionMode());
        assertEquals(0, vo.getVersion());
        assertTrue(vo.isSavedGroupConfigured());
        assertEquals(20L, vo.getGroup().getConfigId());
        assertEquals(4, vo.getGroup().getVersion());
        verify(settingsDao, never()).insertIfAbsent(anyString(), anyString(), anyString());
        verify(configDao, never()).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void firstCombinedSaveClearsOldIdentityAndCredentialsEvenWhenDisabled() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 3));
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_old",
                null, "kms://old", 1, 2);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_old",
                null, "kms://group", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 4));

        service.updateConfiguration(100L, "FEISHU", combinedRequest(3, "HTTP", false,
                "", "", null, null, false));

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(configDao, org.mockito.Mockito.times(2)).upsertExplicit(captor.capture());
        List<PlatformImChannelConfigDO> written = captor.getAllValues();
        assertTrue(written.stream().anyMatch(item -> "NOTIFY".equals(item.getPurpose())));
        assertTrue(written.stream().anyMatch(item -> "GROUP_CHAT".equals(item.getPurpose())));
        for (PlatformImChannelConfigDO item : written) {
            assertEquals(0, item.getEnabled());
            assertEquals(null, item.getAppKey());
            assertEquals(null, item.getCredentialRef());
        }
        verify(settingsDao).update("FEISHU", "COMBINED", "HTTP");
    }

    @Test
    void firstEnableRequiresFreshSecretEvenForTheSameAppId() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 3));
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_same",
                null, "kms://group", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);

        BizException error = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU", combinedRequest(3, "HTTP", true,
                        "cli_same", null, null, "vt", false)));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), error.getCode());
        verify(configDao, never()).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void savedCombinedEditKeepsItsOwnSecretWhenBlank() throws Exception {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 5));
        String bundle = "{\"v\":1,\"appSecret\":\"old-secret\",\"verificationToken\":\"old-token\"}";
        when(secretCrypto.decrypt("kms://bundle")).thenReturn(bundle);
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_same",
                null, "kms://bundle", 1, 3);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_same",
                null, "kms://bundle", 1, 3);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 6));

        service.updateConfiguration(100L, "FEISHU", combinedRequest(5, "HTTP", true,
                "cli_same", null, null, null, false));

        verify(configDao, org.mockito.Mockito.times(2)).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
        verify(settingsDao).update("FEISHU", "COMBINED", "HTTP");
    }

    @Test
    void staleOrMissingVersionIsRejectedWithoutWrites() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 5));

        BizException stale = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU", combinedRequest(4, "HTTP", false,
                        "", "", null, null, false)));
        assertEquals(ErrorCode.CONFLICT.getCode(), stale.getCode());

        BizException missing = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU", combinedRequest(null, "HTTP", false,
                        "", "", null, null, false)));
        assertEquals(ErrorCode.CONFLICT.getCode(), missing.getCode());

        verify(configDao, never()).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
        verify(settingsDao, never()).update(anyString(), anyString(), anyString());
    }

    @Test
    void changedGroupIdentityWithBindingsRequiresExplicitConfirmation() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 5));
        String bundle = "{\"v\":1,\"appSecret\":\"old-secret\",\"verificationToken\":\"old-token\"}";
        when(secretCrypto.decrypt("kms://bundle")).thenReturn(bundle);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_old",
                null, "kms://bundle", 1, 3);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(feishuBindings.countSharedByConfig(20L)).thenReturn(2L);
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 6));

        BizException error = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU", combinedRequest(5, "HTTP", true,
                        "cli_new", "new-secret", null, "new-token", false)));
        assertEquals(ErrorCode.CONFLICT.getCode(), error.getCode());
        verify(configDao, never()).upsertExplicit(any());

        service.updateConfiguration(100L, "FEISHU", combinedRequest(5, "HTTP", true,
                "cli_new", "new-secret", null, "new-token", true));
        verify(configDao, org.mockito.Mockito.times(2)).upsertExplicit(any());
    }

    @Test
    void impactReportsOnlyAggregateBindingCounts() {
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 2));
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_old",
                null, "kms://group", 1, 3);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(feishuBindings.countSharedByConfig(20L)).thenReturn(3L);

        ImChannelImpactVO impact = service.previewImpact(100L, "FEISHU",
                combinedRequest(2, "HTTP", true, "cli_new", null, null, "token", false));

        assertTrue(impact.isSavedGroupConfigured());
        assertTrue(impact.isIdentityChanged());
        assertEquals(3, impact.getGroupBindingCount());
        assertTrue(impact.isRequireConfirmation());
        assertEquals("cli_old", impact.getCurrentGroupAppKey());
        assertEquals("cli_new", impact.getNewGroupAppKey());
    }

    @Test
    void splitSaveWritesTheChannelSubscriptionToBothPurposes() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(null);
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "LONG_CONNECTION", 2));

        UpdateImChannelConfigRequest request = new UpdateImChannelConfigRequest();
        request.setExpectedVersion(1);
        request.setRobotMode("SPLIT");
        request.setSubscriptionMode("LONG_CONNECTION");
        request.setNotify(bot(true, "cli_notify", "notify-secret", null, "notify-token"));
        request.setGroup(bot(true, "cli_group", "group-secret", null, "group-token"));

        service.updateConfiguration(100L, "FEISHU", request);

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(configDao, org.mockito.Mockito.times(2)).upsertExplicit(captor.capture());
        assertTrue(captor.getAllValues().stream()
                .allMatch(item -> "LONG_CONNECTION".equals(item.getSubscriptionMode())));
        verify(settingsDao).update("FEISHU", "SPLIT", "LONG_CONNECTION");
    }

    @Test
    void changedApplicationDropsTheOldCallbackTokenEvenInLongConnectionMode() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "COMBINED", "LONG_CONNECTION", 7));
        String bundle = "{\"v\":1,\"appSecret\":\"old-secret\",\"verificationToken\":\"old-token\"}";
        when(secretCrypto.decrypt("kms://bundle")).thenReturn(bundle);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_old",
                null, "kms://bundle", 1, 3);
        group.setSubscriptionMode("LONG_CONNECTION");
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(settingsDao.find("FEISHU"))
                .thenReturn(settings("FEISHU", "COMBINED", "LONG_CONNECTION", 8));

        service.updateConfiguration(100L, "FEISHU", combinedRequest(7, "LONG_CONNECTION", true,
                "cli_new", "new-secret", null, null, true));

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(configDao, org.mockito.Mockito.times(2)).upsertExplicit(captor.capture());
        for (PlatformImChannelConfigDO written : captor.getAllValues()) {
            assertTrue(written.getCredentialRef().contains("new-secret"));
            assertFalse(written.getCredentialRef().contains("old-token"));
        }
    }

    @Test
    void legacyWritesAdvanceTheChannelVersion() {
        when(settingsDao.find("DINGTALK")).thenReturn(settings("DINGTALK", "SPLIT", "HTTP", 2));

        service.updateDingTalk(100L, legacyRequest(false, "ding-key", "ding-secret"));

        verify(settingsDao, atLeastOnce()).incrementVersion("DINGTALK");
    }

    @Test
    void combinedChannelsRejectLegacySinglePurposeWrites() {
        when(settingsDao.find("DINGTALK")).thenReturn(settings("DINGTALK", "COMBINED", "HTTP", 3));

        BizException error = assertThrows(BizException.class, () ->
                service.updateDingTalk(100L, legacyRequest(true, "ding-key", "ding-secret")));

        assertEquals(ErrorCode.CONFLICT.getCode(), error.getCode());
        verify(configDao, never()).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void explicitlySavedSplitChannelRejectsLegacySinglePurposeWrites() {
        ImChannelSettingsDO explicit = settings("DINGTALK", "SPLIT", "HTTP", 3);
        explicit.setExplicitSaved(1);
        when(settingsDao.find("DINGTALK")).thenReturn(explicit);

        BizException error = assertThrows(BizException.class, () ->
                service.updateDingTalk(100L, legacyRequest(false, "ding-key", "ding-secret")));

        assertEquals(ErrorCode.CONFLICT.getCode(), error.getCode());
        verify(configDao, never()).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void legacyWritesStayAllowedUntilTheChannelIsExplicitlySaved() {
        ImChannelSettingsDO neverExplicit = settings("DINGTALK", "SPLIT", "HTTP", 2);
        neverExplicit.setExplicitSaved(0);
        when(settingsDao.find("DINGTALK")).thenReturn(neverExplicit);

        service.updateDingTalk(100L, legacyRequest(false, "ding-key", "ding-secret"));

        verify(configDao).upsert(any());
        verify(settingsDao, atLeastOnce()).incrementVersion("DINGTALK");
    }

    @Test
    void combinedSaveRejectsALegacyOccupiedIdentityWithoutWrites() {
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        doThrow(new ImIdentityConflictException(
                ImIdentityConflictReason.LEGACY_BINDING_OCCUPIED, List.of(7L)))
                .when(guard).assertGroupChatIdentityAvailable("FEISHU", "cli_occupied", null);
        PlatformImChannelConfigService guarded = guardedService(guard);
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(null);

        ImIdentityConflictException error = assertThrows(ImIdentityConflictException.class, () ->
                guarded.updateConfiguration(100L, "FEISHU", combinedRequest(1, "HTTP", false,
                        "cli_occupied", null, null, null, false)));

        assertEquals(ImIdentityConflictReason.LEGACY_BINDING_OCCUPIED, error.getReason());
        verify(configDao, never()).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
        verify(settingsDao, never()).update(anyString(), anyString(), anyString());
    }

    @Test
    void splitNotifyEventConnectionRejectsALegacyOccupiedIdentity() {
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        doThrow(new ImIdentityConflictException(
                ImIdentityConflictReason.LEGACY_BINDING_OCCUPIED, List.of(7L)))
                .when(guard).assertGroupChatIdentityAvailable("FEISHU", "cli_notifyOccupied", null);
        PlatformImChannelConfigService guarded = guardedService(guard);
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(null);

        UpdateImChannelConfigRequest request = splitRequest(1, "LONG_CONNECTION");
        request.setNotify(bot(true, "cli_notifyOccupied", "notify-secret", null, null));
        request.setGroup(bot(true, "cli_groupOk", "group-secret", null, null));

        assertThrows(ImIdentityConflictException.class,
                () -> guarded.updateConfiguration(100L, "FEISHU", request));

        verify(guard).assertGroupChatIdentityAvailable("FEISHU", "cli_groupOk", null);
        verify(guard).assertGroupChatIdentityAvailable("FEISHU", "cli_notifyOccupied", null);
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void dingtalkSplitOnlyChecksTheGroupIdentityForLegacyConflicts() {
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        PlatformImChannelConfigService guarded = guardedService(guard);
        when(settingsDao.findForUpdate("DINGTALK")).thenReturn(settings("DINGTALK", "SPLIT", "HTTP", 1));
        when(settingsDao.find("DINGTALK")).thenReturn(settings("DINGTALK", "SPLIT", "HTTP", 2));
        when(configDao.findByProviderAndPurpose("DINGTALK", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("DINGTALK", "GROUP_CHAT")).thenReturn(null);

        UpdateImChannelConfigRequest request = splitRequest(1, "HTTP");
        request.setNotify(bot(true, "ding_notify", "notify-secret", "robot-n", null));
        request.setGroup(bot(true, "ding_group", "group-secret", "robot-g", null));

        guarded.updateConfiguration(100L, "DINGTALK", request);

        verify(guard).assertGroupChatIdentityAvailable("DINGTALK", "ding_group", "robot-g");
        verify(guard, never()).assertGroupChatIdentityAvailable("DINGTALK", "ding_notify", "robot-n");
    }

    @Test
    void disabledIdentityChangeClearsTheOldCredentialInsteadOfKeepingIt() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 5));
        String bundle = "{\"v\":1,\"appSecret\":\"old-secret\",\"verificationToken\":\"old-token\"}";
        when(secretCrypto.decrypt("kms://bundle")).thenReturn(bundle);
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_old",
                null, "kms://bundle", 1, 3);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_old",
                null, "kms://bundle", 1, 3);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);

        service.updateConfiguration(100L, "FEISHU", combinedRequest(5, "HTTP", false,
                "cli_new", null, null, null, true));

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(configDao, never()).upsert(any());
        verify(configDao, org.mockito.Mockito.times(2)).upsertExplicit(captor.capture());
        for (PlatformImChannelConfigDO written : captor.getAllValues()) {
            assertEquals("cli_new", written.getAppKey());
            assertEquals(null, written.getCredentialRef());
        }
    }

    @Test
    void reEnablingAfterAnIdentityChangeRequiresAFreshSecret() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 6));
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_new",
                null, null, 0, 4);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_new",
                null, null, 0, 4);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);

        BizException error = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU", combinedRequest(6, "HTTP", true,
                        "cli_new", null, null, null, false)));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), error.getCode());
        verify(configDao, never()).upsertExplicit(any());
        verify(configDao, never()).upsert(any());
    }

    @Test
    void groupIdentityChangeMarksSharedBindingsAsNeedingReconfirmation() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 3));
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_old",
                null, "kms://group", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(feishuBindings.countSharedByConfig(20L)).thenReturn(2L);

        service.updateConfiguration(100L, "FEISHU", combinedRequest(3, "HTTP", false,
                "cli_new", null, null, null, true));

        verify(feishuBindings).markSharedNeedsRebind(20L, 100L);
    }

    @Test
    void dingtalkGroupIdentityChangeMarksSharedBindings() {
        when(settingsDao.findForUpdate("DINGTALK")).thenReturn(settings("DINGTALK", "SPLIT", "HTTP", 1));
        when(settingsDao.find("DINGTALK")).thenReturn(settings("DINGTALK", "SPLIT", "HTTP", 2));
        PlatformImChannelConfigDO group = row(20L, "DINGTALK", "GROUP_CHAT", "ding_old",
                "robot_old", "kms://group", 1, 2);
        when(configDao.findByProviderAndPurpose("DINGTALK", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("DINGTALK", "GROUP_CHAT")).thenReturn(group);

        UpdateImChannelConfigRequest request = splitRequest(1, "HTTP");
        request.setGroup(bot(true, "ding_new", "group-secret", "robot_new", null));

        service.updateConfiguration(100L, "DINGTALK", request);

        verify(dingtalkBindings).markSharedNeedsRebind(20L, 100L);
    }

    @Test
    void anUnchangedGroupIdentityKeepsSharedBindingsConfirmed() {
        when(settingsDao.findForUpdate("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 3));
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_same",
                null, "kms://group", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(feishuBindings.countSharedByConfig(20L)).thenReturn(2L);

        service.updateConfiguration(100L, "FEISHU", combinedRequest(3, "HTTP", false,
                "cli_same", null, null, null, true));

        verify(feishuBindings, never()).markSharedNeedsRebind(any(), any());
    }

    @Test
    void sameIdentityWithDifferentCredentialsIsReportedAsLegacyConflict() {
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_same",
                null, "kms://notify", 1, 2);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_same",
                null, "kms://shared", 1, 2);
        when(settingsDao.find("FEISHU")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://notify")).thenReturn("notify-secret");
        when(secretCrypto.decrypt("kms://shared"))
                .thenReturn("{\"v\":1,\"appSecret\":\"group-secret\"}");

        ImChannelConfigVO vo = service.configuration("FEISHU");

        assertTrue(vo.isLegacyConflict());
        assertTrue(vo.isSavedGroupConfigured());
        assertEquals("SPLIT", vo.getRobotMode());
    }

    @Test
    void resolveEffectiveExposesSplitHttpBotsAndDecodedSecrets() {
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_notify",
                null, "kms://n", 1, 2);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_group",
                null, "kms://g", 1, 3);
        when(settingsDao.find("FEISHU")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://n")).thenReturn("notify-secret");
        when(secretCrypto.decrypt("kms://g")).thenReturn("{\"v\":1,\"appSecret\":\"group-secret\"}");

        ImEffectiveChannelConfig effective = service.resolveEffective("FEISHU");

        assertEquals("SPLIT", effective.robotMode());
        assertEquals("HTTP", effective.subscriptionMode());
        assertEquals("notify-secret", effective.notifyBot().appSecret());
        assertEquals("group-secret", effective.groupBot().appSecret());
        assertEquals(null, effective.unified());
        assertFalse(effective.legacyConflict());
    }

    @Test
    void resolveEffectiveUsesTheGroupRowForACombinedLongConnection() {
        when(settingsDao.find("FEISHU"))
                .thenReturn(settings("FEISHU", "COMBINED", "LONG_CONNECTION", 4));
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_one",
                null, "kms://g", 1, 3);
        group.setSubscriptionMode("LONG_CONNECTION");
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://g"))
                .thenReturn("{\"v\":1,\"appSecret\":\"group-secret\"}");

        ImEffectiveChannelConfig effective = service.resolveEffective("FEISHU");

        assertEquals("COMBINED", effective.robotMode());
        assertEquals("LONG_CONNECTION", effective.subscriptionMode());
        assertEquals(20L, effective.unified().configId());
        assertEquals("cli_one", effective.unified().appKey());
        assertTrue(effective.unified().ready());
    }

    @Test
    void resolveEffectiveTreatsWecomAsOneCombinedBot() {
        PlatformImChannelConfigDO notify = row(30L, "WECOM", "NOTIFY", "bot_1",
                null, "kms://w", 1, 2);
        notify.setSubscriptionMode(null);
        when(settingsDao.find("WECOM")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(notify);
        when(secretCrypto.decrypt("kms://w")).thenReturn("wecom-secret");

        ImEffectiveChannelConfig effective = service.resolveEffective("WECOM");

        assertEquals("COMBINED", effective.robotMode());
        assertEquals("LONG_CONNECTION", effective.subscriptionMode());
        assertEquals("bot_1", effective.unified().appKey());
        assertEquals("wecom-secret", effective.notifyBot().appSecret());
    }

    @Test
    void wecomConfigurationSaveValidatesVersionAndFixedMode() {
        when(settingsDao.findForUpdate("WECOM"))
                .thenReturn(settings("WECOM", "COMBINED", "LONG_CONNECTION", 1));
        when(settingsDao.find("WECOM"))
                .thenReturn(settings("WECOM", "COMBINED", "LONG_CONNECTION", 2));
        when(configDao.selectedProvider()).thenReturn("WECOM");

        service.updateConfiguration(100L, "WECOM", combinedRequest(1, "LONG_CONNECTION", true,
                "bot_1", "bot-secret", null, null, false));

        verify(configDao).upsert(argThat(item -> "bot_1".equals(item.getAppKey())));

        UpdateImChannelConfigRequest wrongMode = combinedRequest(1, "LONG_CONNECTION", false,
                "bot_1", null, null, null, false);
        wrongMode.setRobotMode("SPLIT");
        BizException modeError = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "WECOM", wrongMode));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), modeError.getCode());

        UpdateImChannelConfigRequest wrongSubscription = combinedRequest(1, "UNKNOWN", false,
                "bot_1", null, null, null, false);
        BizException subscriptionError = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "WECOM", wrongSubscription));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), subscriptionError.getCode());

        BizException stale = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "WECOM", combinedRequest(0, "HTTP", true,
                        "bot_1", null, null, "token", false)));
        assertEquals("im.channel_version_conflict", stale.getMessageKey());
        verify(settingsDao, never()).update("WECOM", "COMBINED", "HTTP");
    }

    @Test
    void splitModeRejectsSameIdentityWithDifferentCredentials() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_same",
                null, "kms://n", 1, 2);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_same",
                null, "kms://g", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://n")).thenReturn("{\"v\":1,\"appSecret\":\"a\",\"verificationToken\":\"t\"}");
        when(secretCrypto.decrypt("kms://g")).thenReturn("{\"v\":1,\"appSecret\":\"b\",\"verificationToken\":\"t\"}");
        UpdateImChannelConfigRequest request = splitRequest(1, "HTTP");
        request.setNotify(bot(true, "cli_same", "a", null, "t"));
        request.setGroup(bot(true, "cli_same", "b", null, "t"));

        BizException error = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "FEISHU", request));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), error.getCode());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void validationRejectsIncompleteOrInvalidBotsBeforeWriting() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        BizException appKeyError = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU",
                        combinedRequest(1, "HTTP", true, null, "s", null, "t", false)));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), appKeyError.getCode());

        BizException appIdError = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU",
                        combinedRequest(1, "HTTP", false, "bad-id", null, null, null, false)));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), appIdError.getCode());

        BizException baseUrlError = assertThrows(BizException.class, () -> {
            UpdateImChannelConfigRequest request = combinedRequest(1, "HTTP", false,
                    "cli_ok", null, null, null, false);
            request.getUnified().setBaseUrl("http://insecure.example.com");
            service.updateConfiguration(100L, "FEISHU", request);
        });
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), baseUrlError.getCode());

        BizException modeError = assertThrows(BizException.class, () -> {
            UpdateImChannelConfigRequest request = combinedRequest(1, "HTTP", false,
                    null, null, null, null, false);
            request.setRobotMode("BOTH");
            service.updateConfiguration(100L, "FEISHU", request);
        });
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), modeError.getCode());

        BizException subscriptionError = assertThrows(BizException.class, () -> {
            UpdateImChannelConfigRequest request = combinedRequest(1, "POLL", false,
                    null, null, null, null, false);
            service.updateConfiguration(100L, "FEISHU", request);
        });
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), subscriptionError.getCode());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void splitValidationRequiresFreshSecretsAndTokensForChangedApplications() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        PlatformImChannelConfigDO existing = row(10L, "FEISHU", "NOTIFY", "cli_old",
                null, "kms://n", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(existing);
        when(secretCrypto.decrypt("kms://n"))
                .thenReturn("{\"v\":1,\"appSecret\":\"old\",\"verificationToken\":\"old-token\"}");
        UpdateImChannelConfigRequest noSecret = splitRequest(1, "HTTP");
        noSecret.setNotify(bot(true, "cli_new", null, null, "t"));
        BizException secretError = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "FEISHU", noSecret));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), secretError.getCode());

        UpdateImChannelConfigRequest noToken = splitRequest(1, "HTTP");
        noToken.setNotify(bot(true, "cli_new", "s", null, null));
        BizException tokenError = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "FEISHU", noToken));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), tokenError.getCode());
    }

    @Test
    void splitValidationRequiresTokensOnFirstEnableAndRobotCodeForDingTalk() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        UpdateImChannelConfigRequest noToken = splitRequest(1, "HTTP");
        noToken.setNotify(bot(true, "cli_new", "s", null, null));
        BizException tokenError = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "FEISHU", noToken));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), tokenError.getCode());

        when(settingsDao.findForUpdate("DINGTALK"))
                .thenReturn(settings("DINGTALK", "SPLIT", "HTTP", 1));
        UpdateImChannelConfigRequest dingTalk = new UpdateImChannelConfigRequest();
        dingTalk.setExpectedVersion(1);
        dingTalk.setRobotMode("COMBINED");
        dingTalk.setUnified(bot(true, "ding_key", "s", null, null));
        BizException robotCodeError = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "DINGTALK", dingTalk));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), robotCodeError.getCode());
    }

    @Test
    void combinedIdentityChangeNeedsANewSecretWhenEnabled() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "COMBINED", "HTTP", 3));
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_old",
                null, "kms://g", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://g"))
                .thenReturn("{\"v\":1,\"appSecret\":\"old\",\"verificationToken\":\"t\"}");

        BizException error = assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "FEISHU", combinedRequest(3, "HTTP", true,
                        "cli_new", null, null, "t", false)));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), error.getCode());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void dingTalkPreviewCountsGroupBindingsAndKeepsIdentityWarnings() {
        PlatformImChannelConfigDO group = row(20L, "DINGTALK", "GROUP_CHAT", "ding_key",
                "robot", "kms://g", 1, 3);
        when(settingsDao.find("DINGTALK")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("DINGTALK", "GROUP_CHAT")).thenReturn(group);
        when(dingtalkBindings.countSharedByConfig(20L)).thenReturn(4L);

        ImChannelImpactVO impact = service.previewImpact(100L, "DINGTALK",
                combinedRequest(0, "HTTP", true, "ding_new", null, "new-robot", null, false));

        assertTrue(impact.isIdentityChanged());
        assertEquals(4, impact.getGroupBindingCount());
        assertTrue(impact.isRequireConfirmation());
        assertFalse(impact.isSameIdentity());
    }

    @Test
    void unreadableLegacyCredentialsDoNotCountAsAConflict() {
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_same",
                null, "kms://n", 1, 2);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_same",
                null, "kms://g", 1, 2);
        when(settingsDao.find("FEISHU")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://n")).thenThrow(new IllegalStateException("unreadable"));
        when(secretCrypto.decrypt("kms://g")).thenThrow(new IllegalStateException("unreadable"));

        assertFalse(service.configuration("FEISHU").isLegacyConflict());
    }

    @Test
    void runtimeFailuresAreWrappedWithoutLeakingDetails() {
        when(configDao.lockSelection()).thenThrow(new IllegalStateException("db down"));

        assertThrows(com.aliyun.autowonder.common.error.AlreadyLoggedException.class, () ->
                service.updateConfiguration(100L, "FEISHU",
                        combinedRequest(0, "HTTP", false, null, null, null, null, false)));
    }

    @Test
    void previewWithoutASavedGroupReportsNoImpact() {
        when(settingsDao.find("FEISHU")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(null);

        ImChannelImpactVO impact = service.previewImpact(100L, "FEISHU",
                combinedRequest(0, "HTTP", false, "cli_new", null, null, null, false));

        assertFalse(impact.isSavedGroupConfigured());
        assertFalse(impact.isSameIdentity());
        assertFalse(impact.isIdentityChanged());
        assertEquals(0, impact.getGroupBindingCount());
        assertFalse(impact.isRequireConfirmation());

        ImChannelImpactVO noRequest = service.previewImpact(100L, "FEISHU", null);
        assertEquals("SPLIT", noRequest.getRobotMode());
    }

    @Test
    void previewSameIdentityReusesTheStoredGroupIdentity() {
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_same",
                null, "kms://g", 1, 2);
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 2));
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(feishuBindings.countSharedByConfig(20L)).thenReturn(2L);

        ImChannelImpactVO impact = service.previewImpact(100L, "FEISHU",
                splitRequest(2, "HTTP"));

        assertTrue(impact.isSameIdentity());
        assertFalse(impact.isIdentityChanged());
        assertFalse(impact.isRequireConfirmation());
    }

    @Test
    void updateWithoutSettingsStoreUsesSynthesizedDefaults() {
        PlatformImChannelConfigService stateless =
                new PlatformImChannelConfigService(configDao, secretCrypto, json);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(null);
        UpdateImChannelConfigRequest request = new UpdateImChannelConfigRequest();
        request.setNotify(bot(true, "cli_notify", "notify-secret", null, "token"));

        stateless.updateConfiguration(100L, "FEISHU", request);

        verify(configDao).upsertExplicit(argThat(item -> "NOTIFY".equals(item.getPurpose())));
    }

    @Test
    void nullUpdateRequestIsRejected() {
        BizException error = assertThrows(BizException.class,
                () -> service.updateConfiguration(100L, "FEISHU", null));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), error.getCode());
    }

    @Test
    void combinedSaveWithoutAUnifiedDraftKeepsTheStoredValues() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "COMBINED", "HTTP", 2));
        PlatformImChannelConfigDO notify = row(10L, "FEISHU", "NOTIFY", "cli_one",
                null, "kms://g", 1, 2);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_one",
                null, "kms://g", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(notify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://g"))
                .thenReturn("{\"v\":1,\"appSecret\":\"secret\",\"verificationToken\":\"token\"}");
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 3));
        UpdateImChannelConfigRequest request = combinedRequest(2, "HTTP", true,
                null, null, null, null, false);
        request.setUnified(null);

        service.updateConfiguration(100L, "FEISHU", request);

        verify(configDao, org.mockito.Mockito.times(2)).upsert(any());
        verify(configDao, never()).upsertExplicit(any());
    }

    @Test
    void savedCombinedEditCanClearOrReplaceTheEncryptKey() {
        when(settingsDao.findForUpdate("FEISHU"))
                .thenReturn(settings("FEISHU", "COMBINED", "HTTP", 4));
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_one",
                null, "kms://g", 1, 2);
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://g")).thenReturn(
                "{\"v\":1,\"appSecret\":\"secret\",\"verificationToken\":\"token\",\"encryptKey\":\"old-encrypt\"}");
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "COMBINED", "HTTP", 5));
        UpdateImChannelConfigRequest request = combinedRequest(4, "HTTP", true,
                "cli_one", null, null, null, false);
        request.getUnified().setClearEncryptKey(true);

        service.updateConfiguration(100L, "FEISHU", request);

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(configDao, org.mockito.Mockito.times(2)).upsertExplicit(captor.capture());
        assertTrue(captor.getAllValues().stream()
                .noneMatch(item -> item.getCredentialRef().contains("old-encrypt")));
    }

    @Test
    void legacyFeishuWriteAdvancesTheChannelVersion() {
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 1));
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(null);

        service.update(100L, "FEISHU", legacyRequest(true, "cli_key", "secret"));

        verify(settingsDao).incrementVersion("FEISHU");
    }

    @Test
    void configurationMarksIncompleteBotsAsNotReady() {
        PlatformImChannelConfigDO httpNotify = row(10L, "FEISHU", "NOTIFY", "cli_n",
                null, "kms://n", 1, 2);
        PlatformImChannelConfigDO group = row(20L, "FEISHU", "GROUP_CHAT", "cli_g",
                null, "kms://g", 1, 2);
        when(settingsDao.find("FEISHU")).thenReturn(settings("FEISHU", "SPLIT", "HTTP", 2));
        when(configDao.findByProviderAndPurpose("FEISHU", "NOTIFY")).thenReturn(httpNotify);
        when(configDao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        when(secretCrypto.decrypt("kms://n")).thenReturn("secret-without-token");
        when(secretCrypto.decrypt("kms://g")).thenReturn("{\"v\":1,\"appSecret\":\"secret\"}");

        ImChannelConfigVO vo = service.configuration("FEISHU");

        assertFalse(vo.getNotify().isReady());
        assertFalse(vo.getGroup().isReady());

        PlatformImChannelConfigDO dingTalk = row(30L, "DINGTALK", "NOTIFY", "ding",
                null, "kms://d", 1, 2);
        when(settingsDao.find("DINGTALK")).thenReturn(null);
        when(configDao.findByProviderAndPurpose("DINGTALK", "NOTIFY")).thenReturn(dingTalk);
        when(secretCrypto.decrypt("kms://d")).thenReturn("secret");
        assertFalse(service.configuration("DINGTALK").getNotify().isReady());
    }

    @Test
    void notificationCredentialsSupportRawAndMissingPayloads() {
        PlatformImChannelConfigDO raw = new PlatformImChannelConfigDO();
        raw.setProvider("FEISHU");
        raw.setCredentialRef("kms://raw");
        when(secretCrypto.decrypt("kms://raw")).thenReturn("raw-secret");

        ImGroupChatCredentials credentials = service.decryptNotifyCredentials(raw);

        assertEquals("raw-secret", credentials.appSecret());
        assertEquals(null, service.decryptNotifyCredentials(null));
        assertEquals(null, service.decryptNotifyCredentials(new PlatformImChannelConfigDO()));
    }

    private static UpdateImChannelConfigRequest splitRequest(Integer expectedVersion,
            String subscription) {
        UpdateImChannelConfigRequest request = new UpdateImChannelConfigRequest();
        request.setExpectedVersion(expectedVersion);
        request.setRobotMode("SPLIT");
        request.setSubscriptionMode(subscription);
        return request;
    }

    private static UpdateImChannelConfigRequest combinedRequest(Integer expectedVersion,
            String subscription, boolean enabled, String appKey, String appSecret,
            String robotCode, String token, boolean impactConfirmed) {
        UpdateImChannelConfigRequest request = new UpdateImChannelConfigRequest();
        request.setExpectedVersion(expectedVersion);
        request.setRobotMode("COMBINED");
        request.setSubscriptionMode(subscription);
        request.setUnified(bot(enabled, appKey, appSecret, robotCode, token));
        request.setImpactConfirmed(impactConfirmed);
        return request;
    }

    private static ImBotUpdate bot(boolean enabled, String appKey, String appSecret,
                                   String robotCode, String token) {
        ImBotUpdate bot = new ImBotUpdate();
        bot.setEnabled(enabled);
        bot.setAppKey(appKey);
        bot.setAppSecret(appSecret);
        bot.setRobotCode(robotCode);
        bot.setVerificationToken(token);
        return bot;
    }

    private static UpdateDingTalkChannelRequest legacyRequest(boolean enabled, String appKey,
                                                              String secret) {
        UpdateDingTalkChannelRequest request = new UpdateDingTalkChannelRequest();
        request.setEnabled(enabled);
        request.setAppKey(appKey);
        request.setAppSecret(secret);
        request.setRobotCode("robot");
        return request;
    }

    private static ImChannelSettingsDO settings(String provider, String robotMode,
                                                String subscriptionMode, int version) {
        ImChannelSettingsDO row = new ImChannelSettingsDO();
        row.setProvider(provider);
        row.setRobotMode(robotMode);
        row.setSubscriptionMode(subscriptionMode);
        row.setVersion(version);
        return row;
    }

    private static PlatformImChannelConfigDO row(Long id, String provider, String purpose,
            String appKey, String robotCode, String credentialRef, int enabled, int version) {
        PlatformImChannelConfigDO row = new PlatformImChannelConfigDO();
        row.setId(id);
        row.setProvider(provider);
        row.setPurpose(purpose);
        row.setAppKey(appKey);
        row.setRobotCode(robotCode);
        row.setCredentialRef(credentialRef);
        row.setEnabled(enabled);
        row.setVersion(version);
        row.setSubscriptionMode("HTTP");
        return row;
    }
}
