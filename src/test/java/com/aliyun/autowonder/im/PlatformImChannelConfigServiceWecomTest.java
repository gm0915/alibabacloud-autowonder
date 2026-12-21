package com.aliyun.autowonder.im;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.im.dto.ImBotUpdate;
import com.aliyun.autowonder.im.dto.PlatformImChannelConfigVO;
import com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest;
import com.aliyun.autowonder.im.dto.UpdateGroupChatConfigRequest;
import com.aliyun.autowonder.im.dto.UpdateImChannelConfigRequest;
import com.aliyun.autowonder.integration.wecom.WecomBindingDao;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformImChannelConfigServiceWecomTest {
    private static final String AES_KEY = "A".repeat(43);

    private static UpdateImChannelConfigRequest callback(String id, String token, String key) {
        ImBotUpdate bot = new ImBotUpdate();
        bot.setEnabled(true);
        bot.setAppKey(id);
        bot.setVerificationToken(token);
        bot.setEncryptKey(key);
        UpdateImChannelConfigRequest request = new UpdateImChannelConfigRequest();
        request.setExpectedVersion(0);
        request.setRobotMode("COMBINED");
        request.setSubscriptionMode("HTTP");
        request.setUnified(bot);
        return request;
    }

    @Test
    void callbackWithoutBotIdPersistsEncryptedCredentialsAndOnlyReturnsFlags() throws Exception {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        service.setChannelSettingsStore(settings, null, null);
        when(dao.selectedProvider()).thenReturn("WECOM");
        AtomicReference<PlatformImChannelConfigDO> row = new AtomicReference<>();
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenAnswer(call -> row.get());
        when(dao.upsert(any())).thenAnswer(call -> {
            row.set(call.getArgument(0));
            return 1;
        });
        when(keys.encrypt(anyString())).thenAnswer(call -> {
            String bundle = call.getArgument(0);
            when(keys.decrypt("kms://callback")).thenReturn(bundle);
            return "kms://callback";
        });
        ImChannelSettingsDO saved = new ImChannelSettingsDO();
        saved.setVersion(1);
        saved.setSubscriptionMode("HTTP");
        when(settings.find("WECOM")).thenReturn(saved);

        var view = service.updateConfiguration(100L, "WECOM", callback(null, "test-token", AES_KEY));

        assertEquals("HTTP", row.get().getSubscriptionMode());
        assertEquals("kms://callback", row.get().getCredentialRef());
        verify(settings).update("WECOM", "COMBINED", "HTTP");
        assertEquals(1, view.getVersion());
        assertEquals("HTTP", view.getSubscriptionMode());
        assertTrue(view.getUnified().isReady());
        assertFalse(view.getUnified().isSecretConfigured());
        assertTrue(view.getUnified().isVerificationTokenConfigured());
        assertTrue(view.getUnified().isEncryptKeyConfigured());
        String response = new ObjectMapper().writeValueAsString(view);
        assertFalse(response.contains("test-token") || response.contains(AES_KEY)
                || response.contains("kms://callback"));
        assertTrue(service.isGroupChatReady("WECOM"));
        assertFalse(service.isReady("WECOM"));
        var effective = service.resolveEffective("WECOM");
        assertEquals("HTTP", effective.subscriptionMode());
        assertTrue(effective.unified().ready());
        assertEquals("test-token", effective.unified().verificationToken());
        assertEquals(AES_KEY, effective.unified().encryptKey());
        assertNull(effective.unified().appSecret());
    }

    @Test
    void historicalLongConnectionSecretSurvivesMaximumUtf8CallbackBundle() {
        var dao = mock(PlatformImChannelConfigDao.class);
        var crypto = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
        var service = new PlatformImChannelConfigService(dao, crypto);
        String original = "密".repeat(1024);
        String token = "验".repeat(512);
        var row = new AtomicReference<>(stored("bot", crypto.encrypt(original)));
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenAnswer(call -> row.get());
        when(dao.upsert(any())).thenAnswer(call -> {
            row.set(call.getArgument(0));
            row.get().setId(9L);
            return 1;
        });
        var view = service.updateConfiguration(100L, "WECOM", callback(" ", token, AES_KEY));
        assertTrue(view.getUnified().isSecretConfigured());
        String encrypted = row.get().getCredentialRef();
        assertTrue(encrypted.startsWith("enc:v1:") && encrypted.length() <= 65535);
        assertEquals(new ImGroupChatCredentials(original, token, AES_KEY),
                service.decryptNotifyCredentials(row.get()));
    }

    @Test
    void switchingModesKeepsTheSameBotAndBothCredentialSetsAndFencesTheOldRoute() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        UserImIdentityDao identities = mock(UserImIdentityDao.class);
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        service.setWecomIdentityStore(bindings, identities);
        AtomicReference<PlatformImChannelConfigDO> row = new AtomicReference<>(stored("bot", "kms://old"));
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenAnswer(call -> row.get());
        when(dao.upsert(any())).thenAnswer(call -> {
            row.set(call.getArgument(0));
            row.get().setId(9L);
            return 1;
        });
        when(keys.decrypt("kms://old")).thenReturn("raw-secret");
        when(keys.encrypt(anyString())).thenAnswer(call -> "encrypted:" + call.getArgument(0));
        when(keys.decrypt(org.mockito.ArgumentMatchers.startsWith("encrypted:")))
                .thenAnswer(call -> call.getArgument(0, String.class).substring(10));

        var http = service.updateConfiguration(100L, "WECOM", callback(" ", "test-token", AES_KEY));
        assertEquals("bot", http.getUnified().getAppKey());
        assertTrue(http.getUnified().isSecretConfigured());
        assertEquals(5L, row.get().getRouteVersion());
        assertFalse(PlatformImChannelConfigService.isLongConnection(row.get()));
        assertEquals("raw-secret", service.decryptNotifyCredentials(row.get()).appSecret());
        service.updateWecom(100L, request(true, null, "renewed-secret"));
        assertEquals("HTTP", row.get().getSubscriptionMode());
        assertEquals(5L, row.get().getRouteVersion());
        var back = callback(null, " ", " ");
        back.setSubscriptionMode("LONG_CONNECTION");
        service.updateConfiguration(100L, "WECOM", back);
        assertEquals(6L, row.get().getRouteVersion());
        assertEquals("LONG_CONNECTION", row.get().getSubscriptionMode());
        assertEquals(new ImGroupChatCredentials("renewed-secret", "test-token", AES_KEY),
                service.decryptNotifyCredentials(row.get()));
        verify(bindings, never()).deleteByPlatformConfig(9L);
        verify(identities, never()).softDeleteByProvider("WECOM", 100L);
    }

    @Test
    void missingOrInvalidCallbackCredentialsAndCrossBotReuseAreRejectedBeforeWriting() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        var existing = stored("old-bot", "kms://old");
        existing.setSubscriptionMode("HTTP");
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(existing);
        when(keys.decrypt("kms://old")).thenReturn(
                new ImGroupChatCredentials(null, "token", AES_KEY).toJson(new ObjectMapper()));

        assertEquals("im.wecom_callback_token_required", assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "WECOM", callback("new", " ", AES_KEY))).getMessageKey());
        for (String invalid : new String[]{null, " ", "A".repeat(42), "!".repeat(43), AES_KEY + "="}) {
            assertEquals("im.wecom_callback_key_invalid", assertThrows(BizException.class, () ->
                    service.updateConfiguration(100L, "WECOM", callback("new", "token", invalid))).getMessageKey());
        }
        var back = callback("old-bot", null, null);
        back.setSubscriptionMode("LONG_CONNECTION");
        assertThrows(BizException.class, () -> service.updateConfiguration(100L, "WECOM", back));
        verify(dao, never()).upsert(any());
    }

    private static UpdateDingTalkChannelRequest request(boolean enabled, String botId,
                                                        String secret) {
        UpdateDingTalkChannelRequest request = new UpdateDingTalkChannelRequest();
        request.setEnabled(enabled);
        request.setAppKey(botId);
        request.setAppSecret(secret);
        return request;
    }

    private static PlatformImChannelConfigDO stored(String appKey, String credentialRef) {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setPurpose("NOTIFY");
        config.setEnabled(1);
        config.setAppKey(appKey);
        config.setCredentialRef(credentialRef);
        config.setRouteVersion(4L);
        return config;
    }

    @Test
    void savesOneEncryptedCredentialPairForNotificationsAndGroupChat() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(keys.encrypt("secret-1")).thenReturn("kms://wecom");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        PlatformImChannelConfigVO result = service.updateWecom(100L,
                request(true, " bot-1 ", "secret-1"));

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(dao).upsert(captor.capture());
        PlatformImChannelConfigDO saved = captor.getValue();
        assertEquals("WECOM", saved.getProvider());
        assertEquals("NOTIFY", saved.getPurpose());
        assertEquals("LONG_CONNECTION", saved.getSubscriptionMode());
        assertEquals("bot-1", saved.getAppKey());
        assertEquals("kms://wecom", saved.getCredentialRef());
        assertEquals(1, saved.getEnabled());
        assertTrue(result.isReady());
        assertTrue(result.isSelected());
        assertEquals("NOT_APPLICABLE", result.getConnectionStatus());
        verify(dao).disableOthers("WECOM", "NOTIFY", 100L);
        verify(dao).switchProvider("WECOM");
    }

    @Test
    void blankBotIdAndSecretKeepTheStoredCredential() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        PlatformImChannelConfigDO existing = stored("old-bot", "kms://old");
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(existing);
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        service.updateWecom(100L, request(true, "  ", "  "));

        verify(keys, never()).encrypt(anyString());
        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(dao).upsert(captor.capture());
        assertEquals("old-bot", captor.getValue().getAppKey());
        assertEquals("kms://old", captor.getValue().getCredentialRef());
    }

    @Test
    void changingTheBotIdRequiresASecret() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("old-bot", "kms://old"));

        BizException error = assertThrows(BizException.class,
                () -> service.updateWecom(100L, request(true, "new-bot", null)));

        assertEquals("10001", error.getCode());
        assertEquals("im.wecom_secret_required", error.getMessageKey());
        verify(dao, never()).upsert(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void changingTheBotIdInvalidatesOldBindingsAndIdentities() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        UserImIdentityDao identities = mock(UserImIdentityDao.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("old-bot", "kms://old"));
        when(keys.encrypt("new-secret")).thenReturn("kms://new");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        service.setWecomIdentityStore(bindings, identities);

        service.updateWecom(100L, request(true, "new-bot", "new-secret"));

        verify(bindings).deleteByPlatformConfig(9L);
        verify(identities).softDeleteByProvider("WECOM", 100L);
    }

    @Test
    void enabledConfigurationWithoutASecretIsRejected() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));

        BizException error = assertThrows(BizException.class,
                () -> service.updateWecom(100L, request(true, "bot-1", null)));

        assertEquals("28001", error.getCode());
    }

    @Test
    void wecomReadinessOnlyNeedsTheBotIdAndSecret() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        when(dao.selectedProvider()).thenReturn("WECOM");
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("bot-1", "kms://wecom"));
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));

        assertTrue(service.isReady("WECOM"));
        assertTrue(service.isGroupChatReady("WECOM"));
    }

    @Test
    void legacyWecomDefaultsToLongConnection() {
        assertEquals(PlatformImChannelConfigService.SUBSCRIPTION_MODE_LONG_CONNECTION,
                PlatformImChannelConfigService.subscriptionMode(stored("bot", "kms")));
        assertTrue(PlatformImChannelConfigService.isLongConnection(stored("bot", "kms")));
        assertFalse(PlatformImChannelConfigService.isLongConnection(null));
    }

    @Test
    void botIdAndRequestAreRequired() {
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(
                mock(PlatformImChannelConfigDao.class), mock(SecretCrypto.class));

        assertEquals("10001", assertThrows(BizException.class,
                () -> service.updateWecom(100L, null)).getCode());
        assertEquals("im.wecom_bot_id_required", assertThrows(BizException.class,
                () -> service.updateWecom(100L, request(false, null, null))).getMessageKey());
    }

    @Test
    void groupChatUpdateAcceptsTheSharedWecomIdentityWithoutARobotCode() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(keys.encrypt("secret-1")).thenReturn("kms://wecom");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        UpdateGroupChatConfigRequest request = new UpdateGroupChatConfigRequest();
        request.setAppKey(" bot-1 ");
        request.setAppSecret("secret-1");
        request.setEnabled(false);

        var result = service.updateGroupChat(100L, "WECOM", request);

        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(dao).upsert(captor.capture());
        assertEquals("NOTIFY", captor.getValue().getPurpose());
        assertEquals("kms://wecom", captor.getValue().getCredentialRef());
        assertEquals("bot-1", captor.getValue().getAppKey());
        assertNull(captor.getValue().getRobotCode());
        assertEquals(PlatformImChannelConfigService.SUBSCRIPTION_MODE_LONG_CONNECTION,
                captor.getValue().getSubscriptionMode());
        assertEquals("WECOM", result.getProvider());
        assertEquals("LONG_CONNECTION", result.getSubscriptionMode());
    }

    @Test
    void legacyGroupSettingsKeepTheUnifiedCallbackModeAndDoNotCreateASecondBot() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        var row = stored(null, "kms://callback");
        row.setVersion(1);
        row.setSubscriptionMode("HTTP");
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(row);
        when(keys.decrypt("kms://callback")).thenReturn(
                new ImGroupChatCredentials(null, "token", AES_KEY).toJson(new ObjectMapper()));
        var service = new PlatformImChannelConfigService(dao, keys);
        var request = new UpdateGroupChatConfigRequest();
        request.setEnabled(true);
        request.setVersion(0);
        assertEquals("im.channel_version_conflict", assertThrows(BizException.class, () ->
                service.updateGroupChat(100L, "WECOM", request)).getMessageKey());
        request.setVersion(1);
        var response = service.updateGroupChat(100L, "WECOM", request);
        assertEquals("HTTP", response.getSubscriptionMode());
        assertTrue(response.isReady());
        assertFalse(response.isSecretConfigured());
        assertTrue(response.isEncryptKeyConfigured());
        assertTrue(service.groupChat("WECOM").isVerificationTokenConfigured());
        ArgumentCaptor<PlatformImChannelConfigDO> write = ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(dao).upsert(write.capture());
        assertEquals("NOTIFY", write.getValue().getPurpose());
        assertEquals("HTTP", write.getValue().getSubscriptionMode());
        verify(dao, never()).findByProviderAndPurpose("WECOM", "GROUP_CHAT");
    }

    @Test
    void groupChatStatusForWecomUsesTheNotificationRow() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("bot-1", "kms://wecom"));
        when(dao.selectedProvider()).thenReturn("WECOM");
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));

        assertTrue(service.isGroupChatEnabled("WECOM"));
        assertTrue(service.isGroupChatReady("WECOM"));
        assertEquals("bot-1", service.findNotify("WECOM").getAppKey());
    }

    @Test
    void alreadySelectedWecomKeepsTheSelectionInsteadOfSwitching() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("bot-1", "kms://old"));
        when(dao.selectedProvider()).thenReturn("WECOM");
        when(keys.encrypt("new-secret")).thenReturn("kms://new");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        service.updateWecom(100L, request(true, "bot-1", "new-secret"));

        verify(dao).selectProvider("WECOM");
        verify(dao, never()).switchProvider("WECOM");
        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(dao).upsert(captor.capture());
        assertEquals("kms://new", captor.getValue().getCredentialRef());
        assertEquals(4L, captor.getValue().getRouteVersion());
    }

    @Test
    void legacyWecomUpdateWithChannelSettingsIncrementsTheVersionDirectly() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        when(keys.encrypt("secret-1")).thenReturn("kms://wecom");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        service.setChannelSettingsStore(settings, null, null);

        service.updateWecom(100L, request(true, "bot-1", "secret-1"));

        verify(settings).insertIfAbsent("WECOM", "COMBINED", "LONG_CONNECTION");
        verify(settings).incrementVersion("WECOM");
        verify(settings, never()).findForUpdate(anyString());
        verify(settings, never()).update(anyString(), anyString(), anyString());
    }

    @Test
    void disabledNewWecomBotWithoutSecretIsStored() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));

        service.updateWecom(100L, request(false, "bot-1", null));

        verify(dao).upsert(any());
    }

    @Test
    void modeSwitchToLongConnectionWithoutSecretFailsAsNotReady() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        PlatformImChannelConfigDO existing = stored("bot-1", "kms://callback");
        existing.setSubscriptionMode("HTTP");
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(existing);
        when(keys.decrypt("kms://callback")).thenReturn(
                new ImGroupChatCredentials(null, "token", AES_KEY).toJson(new ObjectMapper()));
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        service.setChannelSettingsStore(settings, null, null);
        var back = callback("bot-1", null, null);
        back.getUnified().setEnabled(false);
        back.setSubscriptionMode("LONG_CONNECTION");

        assertEquals("28001", assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "WECOM", back)).getCode());
        verify(dao, never()).upsert(any());
    }

    @Test
    void disabledLongConnectionWithOnlyACallbackTokenIsNotReady() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));
        service.setChannelSettingsStore(settings, null, null);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(null);
        var request = callback("bot-1", "token", null);
        request.setSubscriptionMode("LONG_CONNECTION");
        request.getUnified().setEnabled(false);

        assertEquals("28001", assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "WECOM", request)).getCode());
        verify(dao, never()).upsert(any());
    }

    @Test
    void disabledLongConnectionDraftWithOnlyACallbackTokenRejectsBlankEncryptedReference() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        PlatformImChannelConfigDO existing = stored("bot-1", "kms://old");
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(existing);
        when(keys.decrypt("kms://old")).thenReturn(
                new ImGroupChatCredentials("old-secret", null, null).toJson(new ObjectMapper()));
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        service.setChannelSettingsStore(settings, null, null);
        var request = callback("bot-1", "token", null);
        request.setSubscriptionMode("LONG_CONNECTION");
        request.getUnified().setEnabled(false);

        assertEquals("28001", assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "WECOM", request)).getCode());
        verify(dao, never()).upsert(any());
    }

    @Test
    void disabledWecomUpdateWithoutNewCredentialsKeepsTheStoredReference() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("bot-1", "kms://old"));
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        service.updateWecom(100L, request(false, "bot-1", null));

        verify(keys, never()).decrypt(anyString());
        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(dao).upsert(captor.capture());
        assertEquals("kms://old", captor.getValue().getCredentialRef());
    }

    @Test
    void resavingIdenticalWecomCredentialsKeepsTheStoredReference() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("bot-1", "kms://old"));
        when(keys.decrypt("kms://old")).thenReturn("raw-secret");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        service.updateWecom(100L, request(true, "bot-1", "raw-secret"));

        verify(keys, never()).encrypt(anyString());
        ArgumentCaptor<PlatformImChannelConfigDO> captor =
                ArgumentCaptor.forClass(PlatformImChannelConfigDO.class);
        verify(dao).upsert(captor.capture());
        assertEquals("kms://old", captor.getValue().getCredentialRef());
    }

    @Test
    void blankEncryptedCredentialReferenceIsRejectedAsNotReady() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(keys.encrypt("secret-1")).thenReturn("   ");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        assertEquals("28001", assertThrows(BizException.class, () ->
                service.updateWecom(100L, request(true, "bot-1", "secret-1"))).getCode());
        verify(dao, never()).upsert(any());
    }

    @Test
    void wecomWithoutANotifyRowFallsBackToChannelSettingsForSubscription() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(null);
        when(dao.selectedProvider()).thenReturn("WECOM");
        when(settings.find("WECOM")).thenReturn(null);
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));
        service.setChannelSettingsStore(settings, null, null);

        assertEquals("LONG_CONNECTION", service.resolveEffective("WECOM").subscriptionMode());
        assertEquals("LONG_CONNECTION", service.configuration("WECOM").getSubscriptionMode());

        ImChannelSettingsDO settingsRow = new ImChannelSettingsDO();
        settingsRow.setSubscriptionMode("LONG_CONNECTION");
        when(settings.find("WECOM")).thenReturn(settingsRow);
        assertEquals("LONG_CONNECTION", service.configuration("WECOM").getSubscriptionMode());

        settingsRow.setSubscriptionMode("http");
        assertEquals("HTTP", service.configuration("WECOM").getSubscriptionMode());
    }

    @Test
    void previewImpactReadsTheGroupChatRowForNonWecomProviders() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        PlatformImChannelConfigDO group = stored("cli_group", "kms://group");
        group.setProvider("FEISHU");
        group.setPurpose("GROUP_CHAT");
        when(dao.findByProviderAndPurpose("FEISHU", "GROUP_CHAT")).thenReturn(group);
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));
        service.setChannelSettingsStore(settings, null, null);
        UpdateImChannelConfigRequest request = new UpdateImChannelConfigRequest();
        request.setRobotMode("COMBINED");

        var impact = service.previewImpact(100L, "FEISHU", request);

        assertEquals("cli_group", impact.getCurrentGroupAppKey());
        assertTrue(impact.isSavedGroupConfigured());
    }

    @Test
    void wecomConfigurationReportsUnreadableCredentialsAsMissingSecrets() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY"))
                .thenReturn(stored("bot-1", "kms://wecom"));
        when(keys.decrypt("kms://wecom")).thenThrow(new IllegalStateException("kms down"));
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        var view = service.configuration("WECOM");

        assertFalse(view.getUnified().isSecretConfigured());
        assertFalse(view.getUnified().isReady());
    }

    @Test
    void wecomConfigurationUpdateRequiresAnExpectedVersionWhenSettingsStoreIsPresent() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        ImChannelSettingsDao settings = mock(ImChannelSettingsDao.class);
        PlatformImChannelConfigService service =
                new PlatformImChannelConfigService(dao, mock(SecretCrypto.class));
        service.setChannelSettingsStore(settings, null, null);
        var request = callback("bot-1", "token", AES_KEY);
        request.setExpectedVersion(null);

        assertEquals("im.channel_version_conflict", assertThrows(BizException.class, () ->
                service.updateConfiguration(100L, "WECOM", request)).getMessageKey());
        verify(dao, never()).upsert(any());
    }

    @Test
    void updateDispatchesWecomRequestsToTheLegacyWecomWriter() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(keys.encrypt("secret-1")).thenReturn("kms://wecom");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        var view = service.update(100L, "WECOM", request(true, "bot-1", "secret-1"));

        assertEquals("WECOM", view.getProvider());
        assertTrue(view.isSelected());
        verify(dao).upsert(any());
    }

    @Test
    void wecomCallbackGroupChatReadinessRequiresValidDecryptableCredentials() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        PlatformImChannelConfigDO row = stored("bot-1", "kms://callback");
        row.setSubscriptionMode("HTTP");
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(row);
        when(dao.selectedProvider()).thenReturn("WECOM");
        when(keys.decrypt("kms://callback")).thenReturn(
                new ImGroupChatCredentials(null, "token", AES_KEY).toJson(new ObjectMapper()),
                new ImGroupChatCredentials(null, "token", "bad").toJson(new ObjectMapper()),
                (String) null);
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        assertTrue(service.isGroupChatReady("WECOM"));
        assertFalse(service.isGroupChatReady("WECOM"));
        assertFalse(service.isGroupChatReady("WECOM"));
        assertFalse(service.isReady("WECOM"));
        assertFalse(PlatformImChannelConfigService.isWecomCallbackReady(null));
        assertFalse(PlatformImChannelConfigService.isWecomCallbackReady(
                new ImGroupChatCredentials(null, "token", null)));
        assertFalse(PlatformImChannelConfigService.isWecomCallbackReady(
                new ImGroupChatCredentials(null, null, AES_KEY)));
        assertTrue(PlatformImChannelConfigService.isWecomCallbackReady(
                new ImGroupChatCredentials(null, "token", AES_KEY)));
    }

    @Test
    void legacyWecomUpdateOnCallbackModeReportsReadinessFromCallbackCredentials() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        PlatformImChannelConfigDO existing = stored("bot-1", "kms://callback");
        existing.setSubscriptionMode("HTTP");
        AtomicReference<PlatformImChannelConfigDO> row = new AtomicReference<>(existing);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenAnswer(call -> row.get());
        when(dao.upsert(any())).thenAnswer(call -> {
            PlatformImChannelConfigDO next = call.getArgument(0);
            next.setId(9L);
            row.set(next);
            return 1;
        });
        when(keys.decrypt("kms://callback")).thenReturn(
                new ImGroupChatCredentials(null, "token", AES_KEY).toJson(new ObjectMapper()));
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        var disabled = service.updateWecom(100L, request(false, "bot-1", null));
        assertFalse(disabled.isReady());
        assertFalse(disabled.isSecretConfigured());
        var enabled = service.updateWecom(100L, request(true, "bot-1", null));
        assertTrue(enabled.isReady());
        assertFalse(enabled.isSecretConfigured());
    }

    @Test
    void wecomGroupChatViewReportsCallbackReadinessAndUnreadableCredentials() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        PlatformImChannelConfigDO row = stored("bot-1", "kms://callback");
        row.setSubscriptionMode("HTTP");
        row.setVersion(1);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(row);
        when(keys.decrypt("kms://callback")).thenReturn(null);
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);

        var unreadable = service.groupChat("WECOM");
        assertFalse(unreadable.isSecretConfigured());
        assertFalse(unreadable.isReady());

        when(keys.decrypt("kms://callback")).thenReturn(
                new ImGroupChatCredentials("secret-1", "token", AES_KEY).toJson(new ObjectMapper()));
        UpdateGroupChatConfigRequest request = new UpdateGroupChatConfigRequest();
        request.setEnabled(true);
        request.setVersion(1);
        request.setAppKey("bot-1");
        request.setAppSecret("secret-1");
        request.setVerificationToken("token");
        request.setEncryptKey(AES_KEY);
        var saved = service.updateGroupChat(100L, "WECOM", request);
        assertTrue(saved.isSecretConfigured());
        assertTrue(saved.isReady());
    }

    @Test
    void wecomGroupChatUpdateCreatesTheRowWhenNoPriorConfigExists() {
        PlatformImChannelConfigDao dao = mock(PlatformImChannelConfigDao.class);
        SecretCrypto keys = mock(SecretCrypto.class);
        when(dao.findByProviderAndPurpose("WECOM", "NOTIFY")).thenReturn(null);
        when(keys.encrypt("secret-1")).thenReturn("kms://new");
        PlatformImChannelConfigService service = new PlatformImChannelConfigService(dao, keys);
        UpdateGroupChatConfigRequest request = new UpdateGroupChatConfigRequest();
        request.setVersion(0);
        request.setEnabled(true);
        request.setAppKey("bot-1");
        request.setAppSecret("secret-1");

        var view = service.updateGroupChat(100L, "WECOM", request);

        verify(dao).upsert(any());
        assertEquals("LONG_CONNECTION", view.getSubscriptionMode());
    }
}
