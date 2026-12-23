package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.dto.DirectoryConfigurationRequest;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.security.crypto.SecretCrypto;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

class DirectoryEventServiceEventFlowTest {
    private static final String TOKEN = "verify-token";
    private static final String AES_KEY =
            Base64.getEncoder().withoutPadding().encodeToString(new byte[32]);
    private static final String FEISHU_KEY = "feishu-encryption-key";

    private final DirectoryEventDao dao = mock(DirectoryEventDao.class);
    private final DirectorySourceService sources = mock(DirectorySourceService.class);
    private final DirectoryConfigurationService configs =
            mock(DirectoryConfigurationService.class);
    private final SecretCrypto keys = mock(SecretCrypto.class);
    private final DirectorySyncService sync = mock(DirectorySyncService.class);
    private final DirectoryPublishService publisher = mock(DirectoryPublishService.class);
    private final DirectoryAuditService audits = mock(DirectoryAuditService.class);
    private final DirectoryScheduleService scheduling = mock(DirectoryScheduleService.class);
    private final DirectoryEventService service =
            new DirectoryEventService(dao, sources, configs, keys, sync, publisher, audits);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "scheduling", scheduling);
    }

    // ---------------------------------------------------------------- credentials

    @Test
    void credentialsRejectsUnsupportedSourceType() {
        source("SCIM", "tenant-1", 1);
        assertThrows(
                BizException.class,
                () -> service.credentials(1L, 1L, "token", AES_KEY, false));
        verify(configs, never()).save(anyLong(), any());
        verifyNoInteractions(dao);
    }

    @Test
    void credentialsRequiresTokenAndEncryptKeyWhenNotClearing() {
        source("DINGTALK", "corp-1", 1);
        assertThrows(
                BizException.class, () -> service.credentials(1L, 1L, null, AES_KEY, false));
        assertThrows(
                BizException.class, () -> service.credentials(1L, 1L, "  ", AES_KEY, false));
        assertThrows(
                BizException.class, () -> service.credentials(1L, 1L, "tok", null, false));
        assertThrows(
                BizException.class, () -> service.credentials(1L, 1L, "tok", "  ", false));
        verify(configs, never()).save(anyLong(), any());
        verifyNoInteractions(dao);
    }

    @Test
    void credentialsRequiresBase64KeyForNonFeishuVendors() {
        source("DINGTALK", "corp-1", 1);
        assertThrows(
                BizException.class,
                () -> service.credentials(1L, 1L, "token", "too-short", false));
        source("WECOM", "corp-1", 1);
        assertThrows(
                BizException.class,
                () -> service.credentials(1L, 1L, "token", "too-short", false));
        verify(configs, never()).save(anyLong(), any());
    }

    @Test
    void credentialsFeishuAcceptsNonBase64Key() {
        source("FEISHU", "tenant-1", 1);
        config(2L);
        when(keys.encrypt(anyString())).thenAnswer(inv -> "enc:" + inv.getArgument(0));
        Map<String, Object> result = service.credentials(1L, 1L, "tok", "short-key", false);
        assertEquals(Map.of("configured", true, "version", 2L), result);
        ArgumentCaptor<DirectoryEventCredentialDO> row =
                ArgumentCaptor.forClass(DirectoryEventCredentialDO.class);
        verify(dao).credentialSave(row.capture());
        assertEquals(1L, row.getValue().getSourceId());
        assertEquals("enc:tok", row.getValue().getTokenRef());
        assertEquals("enc:short-key", row.getValue().getEncryptKeyRef());
    }

    @Test
    void credentialsUpdatesEncryptedCredentialAndAudits() {
        source("DINGTALK", "corp-1", 1);
        config(3L);
        when(keys.encrypt("tok")).thenReturn("enc-tok");
        when(keys.encrypt(AES_KEY)).thenReturn("enc-key");

        Map<String, Object> result = service.credentials(1L, 2L, "tok", AES_KEY, false);

        assertEquals(Map.of("configured", true, "version", 3L), result);
        ArgumentCaptor<DirectoryConfigurationRequest> request =
                ArgumentCaptor.forClass(DirectoryConfigurationRequest.class);
        verify(configs).save(eq(1L), request.capture());
        assertEquals(2L, request.getValue().getExpectedVersion());
        ArgumentCaptor<DirectoryEventCredentialDO> row =
                ArgumentCaptor.forClass(DirectoryEventCredentialDO.class);
        verify(dao).credentialSave(row.capture());
        assertEquals(1L, row.getValue().getSourceId());
        assertEquals("enc-tok", row.getValue().getTokenRef());
        assertEquals("enc-key", row.getValue().getEncryptKeyRef());
        verify(dao, never()).revoke(anyLong());
        verify(audits)
                .write(
                        1L, null, 3L, "EVENT_CREDENTIAL_UPDATED", null, null, null, null);
    }

    @Test
    void credentialsClearRevokesWithoutValidatingTokenOrKey() {
        source("DINGTALK", "corp-1", 1);
        config(5L);

        Map<String, Object> result = service.credentials(1L, 9L, null, null, true);

        assertEquals(Map.of("configured", false, "version", 5L), result);
        ArgumentCaptor<DirectoryConfigurationRequest> request =
                ArgumentCaptor.forClass(DirectoryConfigurationRequest.class);
        verify(configs).save(eq(1L), request.capture());
        assertEquals(9L, request.getValue().getExpectedVersion());
        verify(dao).revoke(1L);
        verify(dao, never()).credentialSave(any());
        verify(keys, never()).encrypt(anyString());
        verify(audits)
                .write(
                        1L, null, 5L, "EVENT_CREDENTIAL_REVOKED", null, null, null, null);
    }

    // ---------------------------------------------------------------- challenge

    @Test
    void challengeRequiresWecomSource() {
        source("DINGTALK", "corp-1", 1);
        assertThrows(BizException.class, () -> service.challenge(1L, Map.of()));
        verifyNoInteractions(dao, keys);
    }

    @Test
    void challengeRejectsMissingOrBlankCredential() {
        source("WECOM", "corp-1", 1);
        when(dao.credential(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.challenge(1L, Map.of()));
        DirectoryEventCredentialDO row = new DirectoryEventCredentialDO();
        row.setSourceId(1L);
        row.setVersion(1L);
        row.setTokenRef(" ");
        when(dao.credential(1L)).thenReturn(row);
        assertThrows(BizException.class, () -> service.challenge(1L, Map.of()));
    }

    @Test
    void challengeVerifiesSignatureAndDecryptsEcho() {
        source("WECOM", "corp-1", 1);
        credential(3L, AES_KEY);
        String encrypted = DirectoryEventCrypto.encryptCorporate("echo-123", AES_KEY, "corp-1");
        String timestamp = now();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("timestamp", timestamp);
        query.put("nonce", "n1");
        query.put("echostr", encrypted);
        query.put(
                "msg_signature",
                DirectoryEventCrypto.signature("SHA-1", TOKEN, timestamp, "n1", encrypted));

        assertEquals("echo-123", service.challenge(1L, query));

        Map<String, String> badSignature = new LinkedHashMap<>(query);
        badSignature.put("msg_signature", "deadbeef");
        assertThrows(BizException.class, () -> service.challenge(1L, badSignature));

        Map<String, String> missingEcho = new LinkedHashMap<>(query);
        missingEcho.remove("echostr");
        assertThrows(BizException.class, () -> service.challenge(1L, missingEcho));

        Map<String, String> stale = new LinkedHashMap<>(query);
        stale.put("timestamp", "0");
        assertThrows(BizException.class, () -> service.challenge(1L, stale));
    }

    // ---------------------------------------------------------------- receive common

    @Test
    void receiveRejectsNullAndOversizedBody() {
        assertThrows(BizException.class, () -> service.receive(1L, null, Map.of(), Map.of()));
        String oversized = "a".repeat(1024 * 1024 + 1);
        assertThrows(
                BizException.class, () -> service.receive(1L, oversized, Map.of(), Map.of()));
        verifyNoInteractions(sources, dao, keys);
    }

    @Test
    void receiveRejectsMissingCredential() {
        source("DINGTALK", "corp-1", 1);
        when(dao.credential(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.receive(1L, "{}", Map.of(), Map.of()));
        DirectoryEventCredentialDO row = new DirectoryEventCredentialDO();
        row.setSourceId(1L);
        row.setTokenRef(null);
        when(dao.credential(1L)).thenReturn(row);
        assertThrows(BizException.class, () -> service.receive(1L, "{}", Map.of(), Map.of()));
        row.setTokenRef(" ");
        assertThrows(BizException.class, () -> service.receive(1L, "{}", Map.of(), Map.of()));
        verifyNoInteractions(keys);
    }

    @Test
    void receiveRejectsUnknownSourceType() {
        source("SCIM", "tenant-1", 1);
        credential(1L, AES_KEY);
        assertThrows(BizException.class, () -> service.receive(1L, "{}", Map.of(), Map.of()));
    }

    // ---------------------------------------------------------------- dingtalk

    @Test
    void dingCheckUrlRespondsWithEncryptedSuccess() {
        dingSetup(1, Map.of("appId", "app-1"));
        String body = dingBody("{\"EventType\":\"check_url\"}", "app-1");
        Map<String, String> query = dingQuery(body);

        Object response = service.receive(1L, body, query, Map.of());

        assertTrue(response instanceof Map<?, ?>);
        Map<?, ?> answer = (Map<?, ?>) response;
        assertNotNull(answer.get("msg_signature"));
        assertNotNull(answer.get("timeStamp"));
        assertNotNull(answer.get("nonce"));
        String encrypted = answer.get("encrypt").toString();
        assertEquals(
                "success",
                DirectoryEventCrypto.decryptCorporate(encrypted, AES_KEY, "app-1"));
        assertEquals(
                DirectoryEventCrypto.signature(
                        "SHA-1",
                        TOKEN,
                        answer.get("timeStamp").toString(),
                        answer.get("nonce").toString(),
                        encrypted),
                answer.get("msg_signature"));
        verify(dao, never()).receive(any());
        verifyNoInteractions(publisher);
    }

    @Test
    void dingRereadEventEnqueuesDigestWithConfiguredReceiver() {
        dingSetup(1, Map.of("eventReceiverId", "recv-1"));
        String payload =
                JSON.toJSONString(
                        Map.of(
                                "EventType", "user_added_org",
                                "CorpId", "corp-1",
                                "UserId", "u-1",
                                "EventId", "evt-1"));
        String body = dingBody(payload, "recv-1");

        Object response = service.receive(1L, body, dingQuery(body), Map.of());

        assertTrue(response instanceof Map<?, ?>);
        ArgumentCaptor<DirectoryEventDO> captured =
                ArgumentCaptor.forClass(DirectoryEventDO.class);
        verify(dao).receive(captured.capture());
        DirectoryEventDO event = captured.getValue();
        assertEquals(1L, event.getSourceId());
        assertEquals(7L, event.getCredentialVersion());
        assertEquals(
                DirectoryConfigurationService.digest("evt-1:u-1"), event.getEventId());
        assertEquals("REREAD", event.getEventType());
        assertEquals("u-1", event.getExternalId());
        assertEquals("PENDING", event.getStatus());
    }

    @Test
    void dingLeaveOrgWithCollectionUserIdsAndDigestFallbackEventId() {
        dingSetup(1, Map.of("appId", "app-1"));
        String payload =
                JSON.toJSONString(
                        Map.of(
                                "EventType", "user_leave_org",
                                "CorpId", "corp-1",
                                "UserId", List.of("u-1", "u-2")));
        String body = dingBody(payload, "app-1");

        service.receive(1L, body, dingQuery(body), Map.of());

        ArgumentCaptor<DirectoryEventDO> captured =
                ArgumentCaptor.forClass(DirectoryEventDO.class);
        verify(dao, times(2)).receive(captured.capture());
        List<DirectoryEventDO> events = captured.getAllValues();
        assertEquals("u-1", events.get(0).getExternalId());
        assertEquals("u-2", events.get(1).getExternalId());
        String fallback =
                DirectoryConfigurationService.digest(
                        JSON.toJSONString(JSON.parseObject(payload)));
        assertEquals(
                DirectoryConfigurationService.digest(fallback + ":u-1"),
                events.get(0).getEventId());
        assertEquals(
                DirectoryConfigurationService.digest(fallback + ":u-2"),
                events.get(1).getEventId());
        assertEquals("EXPLICIT_DISABLE", events.get(0).getEventType());
        assertEquals("EXPLICIT_DISABLE", events.get(1).getEventType());
    }

    @Test
    void dingSingleUserIdPausedSourceAndMissingUserId() {
        dingSetup(0, Map.of("appId", "app-1"));
        String single =
                JSON.toJSONString(
                        Map.of(
                                "EventType", "user_added_org",
                                "CorpId", "corp-1",
                                "UserId", "u-3",
                                "EventId", "e-1"));
        String body = dingBody(single, "app-1");
        service.receive(1L, body, dingQuery(body), Map.of());
        ArgumentCaptor<DirectoryEventDO> captured =
                ArgumentCaptor.forClass(DirectoryEventDO.class);
        verify(dao).receive(captured.capture());
        assertEquals("IGNORED_PAUSED", captured.getValue().getStatus());
        assertEquals("u-3", captured.getValue().getExternalId());

        clearInvocations(dao);
        Map<String, Object> noUser = new HashMap<>();
        noUser.put("EventType", "user_added_org");
        noUser.put("CorpId", "corp-1");
        noUser.put("EventId", "e-2");
        String payload = JSON.toJSONString(noUser);
        String body2 = dingBody(payload, "app-1");
        service.receive(1L, body2, dingQuery(body2), Map.of());
        verify(dao).receive(captured.capture());
        assertNull(captured.getValue().getExternalId());
        assertEquals("REREAD", captured.getValue().getEventType());
    }

    @Test
    void dingRejectsInvalidPayloadsAndSignatures() {
        dingSetup(1, Map.of("appId", "app-1"));

        assertThrows(
                BizException.class,
                () -> dingCall("{\"CorpId\":\"corp-1\"}", "app-1", Map.of("appId", "app-1")));
        assertThrows(
                BizException.class,
                () ->
                        dingCall(
                                "{\"EventType\":\"user_added_org\",\"CorpId\":\"corp-x\"}",
                                "app-1",
                                Map.of("appId", "app-1")));
        assertThrows(
                BizException.class,
                () ->
                        dingCall(
                                "{\"EventType\":\"user_added_org\"}",
                                "app-1",
                                Map.of("appId", "app-1")));
        assertThrows(
                BizException.class,
                () ->
                        dingCall(
                                "{\"EventType\":\"user_added_org\",\"CorpId\":\"corp-1\",\"UserId\":\""
                                        + "u".repeat(256)
                                        + "\"}",
                                "app-1",
                                Map.of("appId", "app-1")));
        assertThrows(
                BizException.class,
                () ->
                        dingCall(
                                "{\"EventType\":\"check_url\"}",
                                "app-1",
                                Map.of()));
        assertThrows(
                BizException.class,
                () ->
                        dingCall(
                                "{\"EventType\":\"check_url\"}",
                                "other-receiver",
                                Map.of("appId", "app-1")));
        Map<String, String> tsNonce = new LinkedHashMap<>();
        tsNonce.put("timestamp", now());
        tsNonce.put("nonce", "n1");
        assertThrows(
                RuntimeException.class,
                () -> service.receive(1L, "{", tsNonce, Map.of()));
        assertThrows(
                BizException.class,
                () -> service.receive(1L, "{}", tsNonce, Map.of()));
        assertThrows(
                BizException.class,
                () -> service.receive(1L, "null", tsNonce, Map.of()));

        String okPayload = "{\"EventType\":\"check_url\"}";
        String body = dingBody(okPayload, "app-1");
        Map<String, String> missingSignature = new LinkedHashMap<>(dingQuery(body));
        missingSignature.remove("signature");
        assertThrows(
                BizException.class, () -> service.receive(1L, body, missingSignature, Map.of()));
        Map<String, String> badSignature = new LinkedHashMap<>(dingQuery(body));
        badSignature.put("signature", "deadbeef");
        assertThrows(
                BizException.class, () -> service.receive(1L, body, badSignature, Map.of()));
        Map<String, String> stale = new LinkedHashMap<>(dingQuery(body));
        stale.put("timestamp", "0");
        assertThrows(BizException.class, () -> service.receive(1L, body, stale, Map.of()));
        Map<String, String> missingNonce = new LinkedHashMap<>(dingQuery(body));
        missingNonce.remove("nonce");
        assertThrows(
                BizException.class, () -> service.receive(1L, body, missingNonce, Map.of()));
        verify(dao, never()).receive(any());
    }

    // ---------------------------------------------------------------- feishu

    @Test
    void feishuUrlVerificationReturnsChallenge() throws Exception {
        feishuSetup(1, "app-1");
        String payload =
                JSON.toJSONString(
                        Map.of(
                                "type", "url_verification",
                                "token", TOKEN,
                                "challenge", "chal-1"));
        String body = feishuBody(payload);

        Object response = service.receive(1L, body, Map.of(), Map.of());

        assertEquals(Map.of("challenge", "chal-1"), response);
        verify(dao, never()).receive(any());

        String wrongToken =
                JSON.toJSONString(
                        Map.of(
                                "type", "url_verification",
                                "token", "other",
                                "challenge", "chal-1"));
        String bodyWrongToken = feishuBody(wrongToken);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, bodyWrongToken, Map.of(), Map.of()));
        String noChallenge =
                JSON.toJSONString(Map.of("type", "url_verification", "token", TOKEN));
        String bodyNoChallenge = feishuBody(noChallenge);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, bodyNoChallenge, Map.of(), Map.of()));
    }

    @Test
    void feishuChallengeHonorsSignatureWhenSuppliedAndCannotDowngradeToUnsigned() throws Exception {
        feishuSetup(1, "app-1");
        String body = feishuBody(JSON.toJSONString(Map.of(
                "type", "url_verification", "token", TOKEN, "challenge", "check")));
        Map<String, String> headers = feishuHeaders(body);
        assertEquals(Map.of("challenge", "check"), service.receive(1L, body, Map.of(), headers));
        headers.put("x-lark-signature", "invalid");
        assertThrows(BizException.class, () -> service.receive(1L, body, Map.of(), headers));
        headers.put("x-lark-signature", "");
        assertThrows(BizException.class, () -> service.receive(1L, body, Map.of(), headers));
        verify(dao, never()).receive(any());
    }

    @Test
    void feishuEventEnqueuesRereadAndHandlesCaseInsensitiveHeaders() throws Exception {
        feishuSetup(1, "app-1");
        String payload = feishuPayload(TOKEN, "tenant-1", "app-1", "contact.user.updated_v3", "evt-1", "u-9");
        String body = feishuBody(payload);
        Map<String, String> headers = feishuHeaders(body);

        Object response = service.receive(1L, body, Map.of(), headers);

        assertEquals(Map.of("code", 0), response);
        ArgumentCaptor<DirectoryEventDO> captured =
                ArgumentCaptor.forClass(DirectoryEventDO.class);
        verify(dao).receive(captured.capture());
        DirectoryEventDO event = captured.getValue();
        assertEquals(1L, event.getSourceId());
        assertEquals(3L, event.getCredentialVersion());
        assertEquals(
                DirectoryConfigurationService.digest("evt-1:u-9"), event.getEventId());
        assertEquals("REREAD", event.getEventType());
        assertEquals("u-9", event.getExternalId());
        assertEquals("PENDING", event.getStatus());
    }

    @Test
    void feishuDeletedEventUsesFallbackUserIdAndDisabledSource() throws Exception {
        feishuSetup(0, "app-1");
        String payload =
                JSON.toJSONString(
                        Map.of(
                                "header",
                                Map.of(
                                        "token", TOKEN,
                                        "tenant_key", "tenant-1",
                                        "app_id", "app-1",
                                        "event_type", "contact.user.deleted_v3",
                                        "event_id", "evt-2"),
                                "event", Map.of("user_id", "u-7")));
        String body = feishuBody(payload);

        service.receive(1L, body, Map.of(), feishuHeaders(body));

        ArgumentCaptor<DirectoryEventDO> captured =
                ArgumentCaptor.forClass(DirectoryEventDO.class);
        verify(dao).receive(captured.capture());
        assertEquals("EXPLICIT_DISABLE", captured.getValue().getEventType());
        assertEquals("u-7", captured.getValue().getExternalId());
        assertEquals("IGNORED_PAUSED", captured.getValue().getStatus());

        clearInvocations(dao);
        String noUser = feishuPayload(TOKEN, "tenant-1", "app-1", "contact.user.updated_v3", "evt-3", null);
        String noUserBody = feishuBody(noUser);
        service.receive(1L, noUserBody, Map.of(), feishuHeaders(noUserBody));
        verify(dao).receive(captured.capture());
        assertNull(captured.getValue().getExternalId());
    }

    @Test
    void feishuRejectsInvalidHeadersPayloadAndSignature() throws Exception {
        feishuSetup(1, "app-1");
        String validPayload = feishuPayload(TOKEN, "tenant-1", "app-1", "contact.user.updated_v3", "evt-1", "u-9");
        String body = feishuBody(validPayload);

        String badToken = feishuPayload("other-token", "tenant-1", "app-1", "contact.user.updated_v3", "evt-1", "u-9");
        String badTokenBody = feishuBody(badToken);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, badTokenBody, Map.of(), feishuHeaders(badTokenBody)));

        String badTenant = feishuPayload(TOKEN, "tenant-x", "app-1", "contact.user.updated_v3", "evt-1", "u-9");
        String badTenantBody = feishuBody(badTenant);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, badTenantBody, Map.of(), feishuHeaders(badTenantBody)));

        String badApp = feishuPayload(TOKEN, "tenant-1", "app-2", "contact.user.updated_v3", "evt-1", "u-9");
        String badAppBody = feishuBody(badApp);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, badAppBody, Map.of(), feishuHeaders(badAppBody)));

        String noEventType =
                JSON.toJSONString(
                        Map.of(
                                "header",
                                Map.of(
                                        "token", TOKEN,
                                        "tenant_key", "tenant-1",
                                        "app_id", "app-1",
                                        "event_id", "evt-1"),
                                "event", Map.of("user_id", "u-1")));
        String noEventTypeBody = feishuBody(noEventType);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, noEventTypeBody, Map.of(), feishuHeaders(noEventTypeBody)));

        String noEventId =
                JSON.toJSONString(
                        Map.of(
                                "header",
                                Map.of(
                                        "token", TOKEN,
                                        "tenant_key", "tenant-1",
                                        "app_id", "app-1",
                                        "event_type", "contact.user.updated_v3"),
                                "event", Map.of("user_id", "u-1")));
        String noEventIdBody = feishuBody(noEventId);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, noEventIdBody, Map.of(), feishuHeaders(noEventIdBody)));

        String noAppId =
                JSON.toJSONString(
                        Map.of(
                                "header",
                                Map.of(
                                        "token", TOKEN,
                                        "tenant_key", "tenant-1",
                                        "event_type", "contact.user.updated_v3",
                                        "event_id", "evt-1"),
                                "event", Map.of("user_id", "u-1")));
        String noAppIdBody = feishuBody(noAppId);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, noAppIdBody, Map.of(), feishuHeaders(noAppIdBody)));

        String noHeader =
                JSON.toJSONString(
                        Map.of(
                                "type", "event",
                                "event", Map.of("user_id", "u-1")));
        String noHeaderBody = feishuBody(noHeader);
        assertThrows(
                BizException.class,
                () -> service.receive(1L, noHeaderBody, Map.of(), feishuHeaders(noHeaderBody)));

        Map<String, String> badSignature = new LinkedHashMap<>(feishuHeaders(body));
        badSignature.put("x-lark-signature", "deadbeef");
        assertThrows(
                BizException.class, () -> service.receive(1L, body, Map.of(), badSignature));

        Map<String, String> noTimestamp = new LinkedHashMap<>(feishuHeaders(body));
        noTimestamp.remove("X-Lark-Request-Timestamp");
        assertThrows(
                BizException.class, () -> service.receive(1L, body, Map.of(), noTimestamp));

        Map<String, String> noNonce = new LinkedHashMap<>(feishuHeaders(body));
        noNonce.remove("X-LARK-Request-Nonce");
        assertThrows(
                BizException.class, () -> service.receive(1L, body, Map.of(), noNonce));

        Map<String, String> noSignature = new LinkedHashMap<>(feishuHeaders(body));
        noSignature.remove("x-lark-signature");
        assertThrows(
                BizException.class, () -> service.receive(1L, body, Map.of(), noSignature));

        assertThrows(
                BizException.class, () -> service.receive(1L, "{}", Map.of(), Map.of()));
        assertThrows(
                RuntimeException.class, () -> service.receive(1L, "{", Map.of(), Map.of()));

        String shortCipherBody =
                JSON.toJSONString(
                        Map.of(
                                "encrypt",
                                Base64.getEncoder().encodeToString(new byte[16])));
        assertThrows(
                BizException.class,
                () -> service.receive(1L, shortCipherBody, Map.of(), Map.of()));
        String invalidBase64Body = JSON.toJSONString(Map.of("encrypt", "!!!not-base64!!!"));
        assertThrows(
                BizException.class,
                () -> service.receive(1L, invalidBase64Body, Map.of(), Map.of()));
        verify(dao, never()).receive(any());
    }

    // ---------------------------------------------------------------- wecom

    @Test
    void wecomUpdateEventEnqueuesDigestOfClearXml() {
        wecomSetup(1);
        String clear =
                "<xml><ToUserName><![CDATA[corp-1]]></ToUserName>"
                        + "<ChangeType><![CDATA[update_user]]></ChangeType>"
                        + "<UserID><![CDATA[u-1]]></UserID></xml>";
        WecomCall call = wecomCall(clear, "corp-1");

        Object response = service.receive(1L, call.body(), call.query(), Map.of());

        assertEquals("success", response);
        ArgumentCaptor<DirectoryEventDO> captured =
                ArgumentCaptor.forClass(DirectoryEventDO.class);
        verify(dao).receive(captured.capture());
        DirectoryEventDO event = captured.getValue();
        assertEquals(1L, event.getSourceId());
        assertEquals(4L, event.getCredentialVersion());
        assertEquals(
                DirectoryConfigurationService.digest(
                        DirectoryConfigurationService.digest(clear) + ":u-1"),
                event.getEventId());
        assertEquals("REREAD", event.getEventType());
        assertEquals("u-1", event.getExternalId());
        assertEquals("PENDING", event.getStatus());
    }

    @Test
    void wecomDeleteEventWithoutUserIdAndPausedSource() {
        wecomSetup(0);
        String clear =
                "<xml><ToUserName>corp-1</ToUserName>"
                        + "<ChangeType>delete_user</ChangeType></xml>";
        WecomCall call = wecomCall(clear, "corp-1");

        assertEquals("success", service.receive(1L, call.body(), call.query(), Map.of()));
        ArgumentCaptor<DirectoryEventDO> captured =
                ArgumentCaptor.forClass(DirectoryEventDO.class);
        verify(dao).receive(captured.capture());
        assertEquals("EXPLICIT_DISABLE", captured.getValue().getEventType());
        assertNull(captured.getValue().getExternalId());
        assertEquals("IGNORED_PAUSED", captured.getValue().getStatus());
    }

    @Test
    void wecomRejectsTenantMismatchAndMalformedXml() {
        wecomSetup(1);
        String wrongTenant =
                "<xml><ToUserName>corp-2</ToUserName>"
                        + "<ChangeType>update_user</ChangeType>"
                        + "<UserID>u-1</UserID></xml>";
        WecomCall wrongTenantCall = wecomCall(wrongTenant, "corp-1");
        assertThrows(
                BizException.class,
                () ->
                        service.receive(
                                1L,
                                wrongTenantCall.body(),
                                wrongTenantCall.query(),
                                Map.of()));

        String noTenant = "<xml><ChangeType>update_user</ChangeType></xml>";
        WecomCall noTenantCall = wecomCall(noTenant, "corp-1");
        assertThrows(
                BizException.class,
                () ->
                        service.receive(
                                1L, noTenantCall.body(), noTenantCall.query(), Map.of()));

        String duplicateEncrypt =
                "<xml><Encrypt>a</Encrypt><Encrypt>b</Encrypt></xml>";
        Map<String, String> anyQuery = Map.of("timestamp", now(), "nonce", "w1");
        assertThrows(
                BizException.class,
                () -> service.receive(1L, duplicateEncrypt, anyQuery, Map.of()));
        assertThrows(
                BizException.class, () -> service.receive(1L, "<xml>", anyQuery, Map.of()));
        assertThrows(
                BizException.class,
                () ->
                        service.receive(
                                1L,
                                "<!DOCTYPE x [<!ENTITY e \"v\">]><xml><Encrypt>a</Encrypt></xml>",
                                anyQuery,
                                Map.of()));
        assertThrows(
                BizException.class,
                () ->
                        service.receive(
                                1L,
                                "<xml><ToUserName>corp-1</ToUserName></xml>",
                                anyQuery,
                                Map.of()));

        String longUser =
                "<xml><ToUserName>corp-1</ToUserName>"
                        + "<ChangeType>update_user</ChangeType><UserID>"
                        + "u".repeat(256)
                        + "</UserID></xml>";
        WecomCall longUserCall = wecomCall(longUser, "corp-1");
        assertThrows(
                BizException.class,
                () ->
                        service.receive(
                                1L, longUserCall.body(), longUserCall.query(), Map.of()));
        verify(dao, never()).receive(any());
    }

    @Test
    void wecomRejectsStaleTimestampBadSignatureAndMissingQuery() {
        wecomSetup(1);
        String clear =
                "<xml><ToUserName>corp-1</ToUserName>"
                        + "<ChangeType>update_user</ChangeType><UserID>u-1</UserID></xml>";
        WecomCall call = wecomCall(clear, "corp-1");

        Map<String, String> stale = new LinkedHashMap<>(call.query());
        stale.put("timestamp", "0");
        assertThrows(
                BizException.class, () -> service.receive(1L, call.body(), stale, Map.of()));

        Map<String, String> badSignature = new LinkedHashMap<>(call.query());
        badSignature.put("msg_signature", "deadbeef");
        assertThrows(
                BizException.class,
                () -> service.receive(1L, call.body(), badSignature, Map.of()));

        assertThrows(
                BizException.class,
                () ->
                        service.receive(
                                1L, call.body(), Map.of("nonce", "w1"), Map.of()));
        assertThrows(
                BizException.class,
                () -> service.receive(1L, call.body(), Map.of(), Map.of()));
        verify(dao, never()).receive(any());
    }

    // ---------------------------------------------------------------- list / retry

    @Test
    void listValidatesSourceAndDelegates() {
        source("DINGTALK", "corp-1", 1);
        List<Map<String, Object>> rows = List.of(Map.of("id", 1L));
        when(dao.list(1L)).thenReturn(rows);

        assertSame(rows, service.list(1L));
        verify(sources).findRequired(1L);

        when(sources.findRequired(2L)).thenThrow(DirectoryMappingService.invalid());
        assertThrows(BizException.class, () -> service.list(2L));
    }

    @Test
    void retryRejectsDisabledSourceVersionMismatchMissingEventStaleCredentialAndFailedClaim() {
        retrySetup(0, 5L, 5L, 5L, true, 1);
        assertThrows(BizException.class, () -> service.retry(1L, 9L, 5L));

        retrySetup(1, 5L, 5L, 5L, true, 1);
        assertThrows(BizException.class, () -> service.retry(1L, 9L, 4L));

        retrySetup(1, 5L, 5L, 5L, false, 1);
        assertThrows(BizException.class, () -> service.retry(1L, 9L, 5L));

        retrySetup(1, 5L, 5L, 4L, true, 1);
        assertThrows(BizException.class, () -> service.retry(1L, 9L, 5L));

        retrySetup(1, 5L, 5L, 5L, true, 0);
        assertThrows(BizException.class, () -> service.retry(1L, 9L, 5L));

        verify(audits, never()).write(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void retryAcceptsMatchingVersionsAndWritesAudit() {
        retrySetup(1, 5L, 5L, 5L, true, 1);

        service.retry(1L, 9L, 5L);

        verify(dao).retry(1L, 9L);
        verify(audits)
                .write(1L, null, 5L, "EVENT_RETRY", "event:9", null, null, null);
    }

    // ---------------------------------------------------------------- consume

    @Test
    void consumeRecoversClaimsRunsSyncOncePerSourceAndFinishesEvents() {
        source("DINGTALK", "corp-1", 1);
        credential(5L, AES_KEY);
        DirectoryEventDO first = pendingEvent(10L, 1L, "REREAD", "u-1", null);
        DirectoryEventDO second = pendingEvent(11L, 1L, "REREAD", "u-2", null);
        when(dao.pending()).thenReturn(List.of(first, second));
        when(dao.claim(anyLong())).thenReturn(1);
        when(sync.run(1L, false, null)).thenReturn(run("SUCCEEDED"));

        service.consume();

        verify(dao).recover();
        verify(dao).claim(10L);
        verify(dao).claim(11L);
        verify(sync, times(1)).run(1L, false, null);
        verify(dao).finish(10L, "SUCCEEDED");
        verify(dao).finish(11L, "SUCCEEDED");
        verify(publisher, never()).disableFromTrustedEvent(anyLong(), anyString());
    }

    @Test
    void consumeExplicitDisablePublishesOnlyWhenExternalIdPresent() {
        source("DINGTALK", "corp-1", 1);
        credential(5L, AES_KEY);
        DirectoryEventDO withId = pendingEvent(10L, 1L, "EXPLICIT_DISABLE", "u-1", null);
        DirectoryEventDO withoutId = pendingEvent(11L, 1L, "EXPLICIT_DISABLE", null, null);
        when(dao.pending()).thenReturn(List.of(withId, withoutId));
        when(dao.claim(anyLong())).thenReturn(1);
        when(sync.run(1L, false, null)).thenReturn(run("SUCCEEDED"));

        service.consume();

        verify(publisher).disableFromTrustedEvent(1L, "u-1");
        verify(publisher, times(1)).disableFromTrustedEvent(anyLong(), any());
        verify(dao).finish(10L, "SUCCEEDED");
        verify(dao).finish(11L, "SUCCEEDED");
    }

    @Test
    void consumeSkipsClaimFailureWithoutProcessing() {
        DirectoryEventDO event = pendingEvent(10L, 1L, "REREAD", "u-1", null);
        when(dao.pending()).thenReturn(List.of(event));
        when(dao.claim(10L)).thenReturn(0);

        service.consume();

        verify(dao).recover();
        verify(dao).claim(10L);
        verifyNoInteractions(sources, sync, publisher, scheduling);
        verify(dao, never()).finish(anyLong(), anyString());
    }

    @Test
    void consumeMarksStaleCredentialStatesIgnoredStale() {
        for (long sourceId = 1; sourceId <= 5; sourceId++) {
            DirectorySourceDO s = new DirectorySourceDO();
            s.setId(sourceId);
            s.setSourceType("DINGTALK");
            s.setTenantScope("corp-1");
            s.setEnabled(sourceId == 1 ? 0 : 1);
            when(sources.findRequired(sourceId)).thenReturn(s);
        }
        DirectoryEventDO disabledSource = pendingEvent(10L, 1L, "REREAD", "u-1", null);
        DirectoryEventDO missingCredential = pendingEvent(11L, 2L, "REREAD", "u-1", null);
        DirectoryEventDO nullToken = pendingEvent(12L, 3L, "REREAD", "u-1", null);
        DirectoryEventDO blankToken = pendingEvent(13L, 4L, "REREAD", "u-1", null);
        DirectoryEventDO staleVersion = pendingEvent(14L, 5L, "REREAD", "u-1", null);
        when(dao.pending())
                .thenReturn(
                        List.of(
                                disabledSource,
                                missingCredential,
                                nullToken,
                                blankToken,
                                staleVersion));
        when(dao.claim(anyLong())).thenReturn(1);
        when(dao.credential(2L)).thenReturn(null);
        DirectoryEventCredentialDO nullRow = new DirectoryEventCredentialDO();
        nullRow.setVersion(5L);
        nullRow.setTokenRef(null);
        when(dao.credential(3L)).thenReturn(nullRow);
        DirectoryEventCredentialDO blankRow = new DirectoryEventCredentialDO();
        blankRow.setVersion(5L);
        blankRow.setTokenRef("  ");
        when(dao.credential(4L)).thenReturn(blankRow);
        DirectoryEventCredentialDO staleRow = new DirectoryEventCredentialDO();
        staleRow.setVersion(4L);
        staleRow.setTokenRef("token-ref");
        when(dao.credential(5L)).thenReturn(staleRow);

        service.consume();

        for (long id = 10L; id <= 14L; id++) verify(dao).finish(id, "IGNORED_STALE");
        verifyNoInteractions(sync, publisher, scheduling);
    }

    @Test
    void consumeFailedRunDefersUntilScheduledRetry() {
        source("DINGTALK", "corp-1", 1);
        credential(5L, AES_KEY);
        DirectoryEventDO event = pendingEvent(10L, 1L, "REREAD", "u-1", null);
        when(dao.pending()).thenReturn(List.of(event));
        when(dao.claim(anyLong())).thenReturn(1);
        when(sync.run(1L, false, null)).thenReturn(run("FAILED"));
        Date retryAt = new Date(System.currentTimeMillis() + 60000);
        when(scheduling.nextRetry(1L)).thenReturn(retryAt);

        service.consume();

        verify(dao).deferUntil(10L, retryAt);
        verify(dao, never()).finish(anyLong(), anyString());
    }

    @Test
    void consumeFailedRunWithoutRetryMarksRetryOrDlqByAttempts() {
        source("DINGTALK", "corp-1", 1);
        credential(5L, AES_KEY);
        when(dao.pending())
                .thenReturn(
                        List.of(
                                pendingEvent(10L, 1L, "REREAD", "u-1", null),
                                pendingEvent(11L, 1L, "REREAD", "u-2", 3),
                                pendingEvent(12L, 1L, "REREAD", "u-3", 4)));
        when(dao.claim(anyLong())).thenReturn(1);
        when(sync.run(1L, false, null)).thenReturn(run("FAILED"));
        when(scheduling.nextRetry(1L)).thenReturn(null);

        service.consume();

        verify(dao).finish(10L, "RETRY");
        verify(dao).finish(11L, "RETRY");
        verify(dao).finish(12L, "DLQ");
        verify(sync, times(3)).run(1L, false, null);
    }

    @Test
    void consumePendingReviewFinishesReviewRequired() {
        source("DINGTALK", "corp-1", 1);
        credential(5L, AES_KEY);
        DirectoryEventDO event = pendingEvent(10L, 1L, "REREAD", "u-1", null);
        when(dao.pending()).thenReturn(List.of(event));
        when(dao.claim(anyLong())).thenReturn(1);
        when(sync.run(1L, false, null)).thenReturn(run("PENDING_REVIEW"));

        service.consume();

        verify(dao).finish(10L, "REVIEW_REQUIRED");
        verify(dao, never()).finish(10L, "SUCCEEDED");
        verifyNoInteractions(scheduling);
    }

    @Test
    void consumeLeaseUnavailableDefersEvent() {
        source("DINGTALK", "corp-1", 1);
        credential(5L, AES_KEY);
        DirectoryEventDO event = pendingEvent(10L, 1L, "REREAD", "u-1", null);
        when(dao.pending()).thenReturn(List.of(event));
        when(dao.claim(anyLong())).thenReturn(1);
        when(sync.run(1L, false, null)).thenThrow(new DirectoryLeaseUnavailableException());

        service.consume();

        verify(dao).defer(10L);
        verify(dao, never()).finish(anyLong(), anyString());
    }

    @Test
    void consumeRuntimeFailureInSourceLookupMarksRetry() {
        when(dao.pending()).thenReturn(List.of(pendingEvent(10L, 1L, "REREAD", "u-1", 1)));
        when(dao.claim(anyLong())).thenReturn(1);
        when(sources.findRequired(1L)).thenThrow(new RuntimeException("boom"));

        service.consume();

        verify(dao).finish(10L, "RETRY");
        verifyNoInteractions(sync, publisher, scheduling);
    }

    // ---------------------------------------------------------------- helpers

    private static String now() {
        return Long.toString(Instant.now().getEpochSecond());
    }

    private DirectorySourceDO source(String type, String tenant, int enabled) {
        DirectorySourceDO source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType(type);
        source.setTenantScope(tenant);
        source.setEnabled(enabled);
        when(sources.findRequired(1L)).thenReturn(source);
        return source;
    }

    private DirectoryEventCredentialDO credential(long version, String key) {
        DirectoryEventCredentialDO row = new DirectoryEventCredentialDO();
        row.setSourceId(1L);
        row.setVersion(version);
        row.setTokenRef("token-ref");
        row.setEncryptKeyRef("key-ref");
        when(dao.credential(1L)).thenReturn(row);
        when(keys.decrypt("token-ref")).thenReturn(TOKEN);
        when(keys.decrypt("key-ref")).thenReturn(key);
        return row;
    }

    private DirectoryConfigurationDO config(long version) {
        DirectoryConfigurationDO row = new DirectoryConfigurationDO();
        row.setSourceId(1L);
        row.setVersion(version);
        when(configs.required(1L)).thenReturn(row);
        return row;
    }

    private void dingSetup(int enabled, Map<String, Object> settings) {
        source("DINGTALK", "corp-1", enabled);
        credential(7L, AES_KEY);
        DirectoryConfigurationDO cfg = config(2L);
        when(configs.config(cfg)).thenReturn(settings);
    }

    private String dingBody(String payload, String receiver) {
        String encrypted = DirectoryEventCrypto.encryptCorporate(payload, AES_KEY, receiver);
        return JSON.toJSONString(Map.of("encrypt", encrypted));
    }

    private Map<String, String> dingQuery(String body) {
        String encrypted = JSON.parseObject(body).getString("encrypt");
        String timestamp = now();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("timestamp", timestamp);
        query.put("nonce", "n1");
        query.put(
                "signature",
                DirectoryEventCrypto.signature(
                        "SHA-1", TOKEN, timestamp, "n1", encrypted));
        return query;
    }

    private Object dingCall(String payload, String receiver, Map<String, Object> settings) {
        DirectoryConfigurationDO cfg = config(2L);
        when(configs.config(cfg)).thenReturn(settings);
        String body = dingBody(payload, receiver);
        return service.receive(1L, body, dingQuery(body), Map.of());
    }

    private void feishuSetup(int enabled, String appId) {
        source("FEISHU", "tenant-1", enabled);
        credential(3L, FEISHU_KEY);
        DirectoryConfigurationDO cfg = config(1L);
        when(configs.config(cfg)).thenReturn(Map.of("appId", appId));
    }

    private static String feishuPayload(
            String token,
            String tenant,
            String appId,
            String eventType,
            String eventId,
            String objectUserId) {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("token", token);
        header.put("tenant_key", tenant);
        header.put("app_id", appId);
        header.put("event_type", eventType);
        header.put("event_id", eventId);
        Map<String, Object> event = new LinkedHashMap<>();
        if (objectUserId != null) {
            event.put("object", Map.of("user_id", objectUserId));
        }
        return JSON.toJSONString(Map.of("header", header, "event", event));
    }

    private String feishuBody(String payload) throws Exception {
        return JSON.toJSONString(
                Map.of("encrypt", encryptFeishu(payload, FEISHU_KEY)));
    }

    private Map<String, String> feishuHeaders(String body) throws Exception {
        String timestamp = now();
        String nonce = "fn1";
        String signature =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(
                                                (timestamp + nonce + FEISHU_KEY + body)
                                                        .getBytes(StandardCharsets.UTF_8)));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Lark-Request-Timestamp", timestamp);
        headers.put("X-LARK-Request-Nonce", nonce);
        headers.put("x-lark-signature", signature);
        return headers;
    }

    private static String encryptFeishu(String plain, String encryptKey) {
        try {
            byte[] key =
                    MessageDigest.getInstance("SHA-256")
                            .digest(encryptKey.getBytes(StandardCharsets.UTF_8));
            byte[] iv = new byte[16];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] data = new byte[16 + encrypted.length];
            System.arraycopy(iv, 0, data, 0, 16);
            System.arraycopy(encrypted, 0, data, 16, encrypted.length);
            return Base64.getEncoder().encodeToString(data);
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private void wecomSetup(int enabled) {
        source("WECOM", "corp-1", enabled);
        credential(4L, AES_KEY);
    }

    private WecomCall wecomCall(String clearXml, String receiver) {
        String encrypted = DirectoryEventCrypto.encryptCorporate(clearXml, AES_KEY, receiver);
        String body = "<xml><Encrypt><![CDATA[" + encrypted + "]]></Encrypt></xml>";
        String timestamp = now();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("timestamp", timestamp);
        query.put("nonce", "w1");
        query.put(
                "msg_signature",
                DirectoryEventCrypto.signature(
                        "SHA-1", TOKEN, timestamp, "w1", encrypted));
        return new WecomCall(body, query);
    }

    private record WecomCall(String body, Map<String, String> query) {}

    private void retrySetup(
            int enabled,
            long configVersion,
            long credentialVersion,
            Long eventCredentialVersion,
            boolean eventExists,
            int retryUpdate) {
        source("DINGTALK", "corp-1", enabled);
        config(configVersion);
        credential(credentialVersion, AES_KEY);
        DirectoryEventDO event = null;
        if (eventExists) {
            event = new DirectoryEventDO();
            event.setId(9L);
            event.setSourceId(1L);
            event.setCredentialVersion(eventCredentialVersion);
        }
        when(dao.find(1L, 9L)).thenReturn(event);
        when(dao.retry(1L, 9L)).thenReturn(retryUpdate);
    }

    private static DirectoryEventDO pendingEvent(
            long id, long sourceId, String type, String externalId, Integer attempts) {
        DirectoryEventDO event = new DirectoryEventDO();
        event.setId(id);
        event.setSourceId(sourceId);
        event.setCredentialVersion(5L);
        event.setEventType(type);
        event.setExternalId(externalId);
        event.setAttempts(attempts);
        event.setStatus("PENDING");
        return event;
    }

    private static DirectoryRunDO run(String status) {
        DirectoryRunDO run = new DirectoryRunDO();
        run.setId(50L);
        run.setSourceId(1L);
        run.setStatus(status);
        return run;
    }

    @Test
    void shutdownStopsDirectoryEventsBeforeDataSourceDestruction() {
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.registerBean(DirectoryEventService.class, () -> service);
        context.registerBean(DirectoryScheduleService.class, () -> scheduling);
        context.refresh();
        service.consume();
        verify(dao).recover();
        context.close();
        service.consume();
        verify(dao, times(1)).recover();
    }

    @Test
    void shutdownDrainsCurrentClaimAndDoesNotTakeAnother() throws Exception {
        source("DINGTALK", "corp-1", 1);
        credential(5L, AES_KEY);
        when(dao.pending()).thenReturn(List.of(
                pendingEvent(10L, 1L, "REREAD", "u-1", null),
                pendingEvent(11L, 1L, "REREAD", "u-2", null)));
        when(dao.claim(anyLong())).thenReturn(1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(sync.run(1L, false, null)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(8, TimeUnit.SECONDS));
            return run("SUCCEEDED");
        });
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.registerBean(DirectoryEventService.class, () -> service);
        context.registerBean(DirectoryScheduleService.class, () -> scheduling);
        context.refresh();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var worker = pool.submit(service::consume);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var closing = pool.submit(context::close);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!Boolean.TRUE.equals(ReflectionTestUtils.getField(service, "closing"))) {
                assertTrue(System.nanoTime() < deadline, "shutdown did not reach the consumer");
                Thread.sleep(10);
            }
            assertFalse(closing.isDone());
            release.countDown();
            closing.get(5, TimeUnit.SECONDS);
            worker.get(5, TimeUnit.SECONDS);
            verify(dao).finish(10L, "SUCCEEDED");
            verify(dao, never()).claim(11L);
        } finally {
            release.countDown();
            pool.shutdownNow();
            context.close();
        }
    }
}
