package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.jwt.TokenPayload;
import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.user.dto.LoginResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

class FederationSessionLinkServiceBranchTest {
    private RedisManager redis;
    private SessionService sessions;
    private JwtService jwt;
    private JwtProperties properties;
    private SecretCrypto keys;
    private FederationSessionLinkService service;
    private Map<String, Object> values;
    private Map<String, Map<String, String>> hashes;

    @BeforeEach
    void setUp() {
        redis = mock(RedisManager.class);
        sessions = mock(SessionService.class);
        jwt = mock(JwtService.class);
        properties = new JwtProperties(new org.springframework.mock.env.MockEnvironment());
        keys = mock(SecretCrypto.class);
        service = new FederationSessionLinkService(redis, sessions, jwt, properties, keys);
        values = new HashMap<>();
        hashes = new HashMap<>();
        when(redis.get(any(java.io.Serializable.class)))
                .thenAnswer(call -> values.get((String) call.getArguments()[0]));
        when(redis.exists(anyString()))
                .thenAnswer(
                        call ->
                                values.containsKey(call.getArgument(0))
                                        || hashes.containsKey(call.getArgument(0)));
        when(redis.hgetAll(anyString()))
                .thenAnswer(call -> {
                    Map<String, String> hash = hashes.get(call.getArgument(0));
                    return hash == null ? null : hash;
                });
        when(redis.hset(anyString(), anyString(), anyString()))
                .thenAnswer(
                        call -> {
                            hashes.computeIfAbsent(call.getArgument(0), ignored -> new HashMap<>())
                                    .put(call.getArgument(1), call.getArgument(2));
                            return true;
                        });
    }

    @Test
    void protectEncryptsOnlyIdTokenAndHintReturnsNullWhenAbsent() {
        when(keys.encrypt("raw")).thenReturn("enc");
        when(keys.decrypt("enc")).thenReturn("raw");

        Map<String, String> protectedMap =
                service.protect(Map.of("idToken", "raw", "subject", "s"));
        assertEquals("enc", protectedMap.get("idToken"));
        assertEquals("s", protectedMap.get("subject"));
        assertEquals("raw", service.idTokenHint(protectedMap));
        assertNull(service.idTokenHint(Map.of("subject", "s")));

        assertFalse(service.protect(Map.of("subject", "s")).containsKey("idToken"));
    }

    @Test
    void linkWithoutSessionIdDoesNothing() {
        TokenPayload payload = new TokenPayload(9L, null, "jti");
        when(jwt.parse("access")).thenReturn(payload);
        FederationTicket ticket = ticket(7L, null);
        service.link(ticket, new LoginResponse(9L, "access", "refresh", null));
        verify(redis, never()).set(any(), any(), anyInt());
    }

    @Test
    void linkHandlesMissingAttributesAndBlankIndices() {
        TokenPayload payload = new TokenPayload(9L, null, "jti");
        payload.setSessionId("local-1");
        when(jwt.parse("access")).thenReturn(payload);
        FederationTicket ticket = ticket(7L, null);
        service.link(ticket, new LoginResponse(9L, "access", "refresh", null));

        verify(redis)
                .set(
                        eq("federation:session:local-1"),
                        anyString(),
                        eq(
                                (int)
                                        (properties.getRefreshTtlSeconds()
                                                + properties.getAccessTtlSeconds())));
        assertTrue(hashes.isEmpty());

        TokenPayload payload2 = new TokenPayload(9L, null, "jti");
        payload2.setSessionId("local-2");
        when(jwt.parse("access2")).thenReturn(payload2);
        Map<String, String> blank = new HashMap<>();
        blank.put("sessionIndex", "  ");
        blank.put("upstreamSubject", "");
        blank.put("authIssuedAt", "not-a-number-ignored");
        FederationTicket blankTicket = ticket(7L, blank);
        assertThrows(
                NumberFormatException.class,
                () -> service.link(blankTicket, new LoginResponse(9L, "access2", "refresh", null)));
    }

    @Test
    void linkRejectsSessionClosedBySidTombstone() {
        TokenPayload payload = new TokenPayload(9L, null, "jti");
        payload.setSessionId("local-1");
        when(jwt.parse("access")).thenReturn(payload);
        String sidKey = "federation:index:7:sid:" + sha256("upstream-sid");
        values.put(sidKey + ":closed", 1L);
        FederationTicket ticket =
                ticket(
                        7L,
                        new LinkedHashMap<>(
                                Map.of(
                                        "sessionIndex",
                                        "upstream-sid",
                                        "upstreamSubject",
                                        "subject-1",
                                        "authIssuedAt",
                                        "50")));

        assertThrows(
                BizException.class,
                () -> service.link(ticket, new LoginResponse(9L, "access", "refresh", null)));
        verify(sessions).revokeFederatedSession("local-1", 9L);
    }

    @Test
    void linkRejectsSessionClosedBySubjectTombstoneNotNewerThanTombstone() {
        TokenPayload payload = new TokenPayload(9L, null, "jti");
        payload.setSessionId("local-1");
        when(jwt.parse("access")).thenReturn(payload);
        String subKey = "federation:index:7:sub:" + sha256("subject-1");
        values.put(subKey + ":closed", 100L);
        FederationTicket ticket =
                ticket(
                        7L,
                        new LinkedHashMap<>(
                                Map.of(
                                        "sessionIndex",
                                        "upstream-sid",
                                        "upstreamSubject",
                                        "subject-1",
                                        "authIssuedAt",
                                        "50")));
        assertThrows(
                BizException.class,
                () -> service.link(ticket, new LoginResponse(9L, "access", "refresh", null)));
        verify(sessions).revokeFederatedSession("local-1", 9L);

        reset(sessions);
        TokenPayload newer = new TokenPayload(9L, null, "jti");
        newer.setSessionId("local-2");
        when(jwt.parse("access2")).thenReturn(newer);
        FederationTicket newerTicket =
                ticket(
                        7L,
                        new LinkedHashMap<>(
                                Map.of(
                                        "sessionIndex",
                                        "upstream-sid",
                                        "upstreamSubject",
                                        "subject-1",
                                        "authIssuedAt",
                                        "200")));
        service.link(newerTicket, new LoginResponse(9L, "access2", "refresh", null));
        verify(sessions, never()).revokeFederatedSession(anyString(), anyLong());
    }

    @Test
    void linkWithSubjectButNoSessionIndexSkipsSidTombstoneLookup() {
        TokenPayload payload = new TokenPayload(9L, null, "jti");
        payload.setSessionId("local-1");
        when(jwt.parse("access")).thenReturn(payload);
        FederationTicket ticket =
                ticket(
                        7L,
                        new LinkedHashMap<>(
                                Map.of(
                                        "upstreamSubject",
                                        "subject-1",
                                        "authIssuedAt",
                                        "50")));
        service.link(ticket, new LoginResponse(9L, "access", "refresh", null));
        verify(sessions, never()).revokeFederatedSession(anyString(), anyLong());
    }

    @Test
    void renewSessionGuardsMissingRevokedAndUnlinkedSessions() {
        service.renewSession(null);
        verifyNoInteractions(redis);

        when(sessions.isFederatedSessionRevoked("revoked")).thenReturn(true);
        service.renewSession("revoked");
        verify(redis, never()).get(any(java.io.Serializable.class));

        service.renewSession("missing");
        verify(redis, never()).setExpire(anyString(), anyLong());
    }

    @Test
    void renewSessionRefreshesLinkedIndicesOnlyWhenPresent() {
        values.put(
                "federation:session:local-1",
                "{\"providerId\":\"7\",\"sessionIndex\":\"sid-1\",\"upstreamSubject\":\"sub-1\"}");
        String sidKey = "federation:index:7:sid:" + sha256("sid-1");
        values.put(sidKey, "present");
        service.renewSession("local-1");

        long ttl = properties.getRefreshTtlSeconds() + properties.getAccessTtlSeconds();
        verify(redis).setExpire("federation:session:local-1", ttl);
        verify(redis).setExpire(sidKey, ttl);
        verify(redis, never())
                .setExpire(eq("federation:index:7:sub:" + sha256("sub-1")), anyLong());
    }

    @Test
    void requireSessionHandlesMissingSidRevokedMissingRecordAndMismatch() {
        when(jwt.parse("no-sid")).thenReturn(new TokenPayload(9L, null, "jti"));
        Map<String, String> noSid = service.requireSession("no-sid");
        assertEquals(Map.of("userId", "9"), noSid);

        when(sessions.isFederatedSessionRevoked("local-revoked")).thenReturn(true);
        TokenPayload revoked = new TokenPayload(9L, null, "jti");
        revoked.setSessionId("local-revoked");
        when(jwt.parse("revoked")).thenReturn(revoked);
        BizException error =
                assertThrows(BizException.class, () -> service.requireSession("revoked"));
        assertEquals("36003", error.getCode());

        TokenPayload local = new TokenPayload(9L, null, "jti");
        local.setSessionId("local-missing");
        when(jwt.parse("missing-record")).thenReturn(local);
        Map<String, String> missing = service.requireSession("missing-record");
        assertEquals("9", missing.get("userId"));
        assertEquals("local-missing", missing.get("localSessionId"));

        TokenPayload mismatched = new TokenPayload(8L, null, "jti");
        mismatched.setSessionId("local-mismatch");
        when(jwt.parse("mismatch")).thenReturn(mismatched);
        values.put("federation:session:local-mismatch", "{\"userId\":\"9\",\"providerId\":\"7\"}");
        assertThrows(BizException.class, () -> service.requireSession("mismatch"));
    }

    @Test
    void requireSessionReturnsStringifiedRecordWhenUserMatches() {
        TokenPayload payload = new TokenPayload(9L, null, "jti");
        payload.setSessionId("local-1");
        when(jwt.parse("token")).thenReturn(payload);
        values.put(
                "federation:session:local-1",
                "{\"userId\":\"9\",\"providerId\":\"7\",\"sessionIndex\":\"sid-1\",\"idToken\":\"enc\"}");

        Map<String, String> result = service.requireSession("token");

        assertEquals("9", result.get("userId"));
        assertEquals("7", result.get("providerId"));
        assertEquals("sid-1", result.get("sessionIndex"));
        assertEquals("local-1", result.get("localSessionId"));
    }

    @Test
    void revokeIgnoresNullAndBlankUpstreamIdentifiers() {
        service.revoke(7L, "sid", null);
        service.revoke(7L, "sid", "  ");
        service.revoke(7L, "sid", null, 123L);
        verifyNoInteractions(redis);
    }

    @Test
    void revokeBySidMarksClosedAndRevokesAllLinkedSessions() {
        String key = "federation:index:7:sid:" + sha256("sid-1");
        Map<String, String> linked = new HashMap<>();
        linked.put("local-a", "9");
        linked.put("local-b", "10");
        hashes.put(key, linked);

        service.revoke(7L, "sid", "sid-1", 500L);

        verify(redis).set(eq(key + ":closed"), eq(500L), anyInt());
        verify(sessions).revokeFederatedSession("local-a", 9L);
        verify(sessions).revokeFederatedSession("local-b", 10L);
        verify(redis).hdel(key, "local-a");
        verify(redis).hdel(key, "local-b");
    }

    @Test
    void revokeBySubjectSkipsSessionsIssuedAfterTheRevocationTimestamp() {
        String key = "federation:index:7:sub:" + sha256("sub-1");
        Map<String, String> linked = new HashMap<>();
        linked.put("local-newer", "9");
        linked.put("local-older", "10");
        linked.put("local-unrecorded", "11");
        linked.put("local-no-time", "12");
        hashes.put(key, linked);
        values.put(
                "federation:session:local-newer",
                "{\"authIssuedAt\":\"1000\"}");
        values.put(
                "federation:session:local-older",
                "{\"authIssuedAt\":\"400\"}");
        values.put("federation:session:local-no-time", "{\"providerId\":\"7\"}");
        // local-unrecorded has no session json at all.

        service.revoke(7L, "sub", "sub-1", 500L);

        verify(sessions, never()).revokeFederatedSession("local-newer", 9L);
        verify(redis, never()).hdel(key, "local-newer");
        verify(sessions).revokeFederatedSession("local-older", 10L);
        verify(redis).hdel(key, "local-older");
        verify(sessions).revokeFederatedSession("local-unrecorded", 11L);
        verify(redis).hdel(key, "local-unrecorded");
        verify(sessions).revokeFederatedSession("local-no-time", 12L);
        verify(redis).hdel(key, "local-no-time");
    }

    @Test
    void revokeWithNoLinkedHashStillRecordsTombstone() {
        String key = "federation:index:7:sid:" + sha256("sid-none");
        service.revoke(7L, "sid", "sid-none");
        verify(redis).set(eq(key + ":closed"), anyLong(), anyInt());
        verify(sessions, never()).revokeFederatedSession(anyString(), anyLong());
    }

    private static FederationTicket ticket(Long provider, Map<String, String> attributes) {
        FederationTicket ticket = new FederationTicket();
        ticket.setProviderId(provider);
        ticket.setIssuer("https://idp.test");
        ticket.setSessionAttributes(attributes);
        return ticket;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
