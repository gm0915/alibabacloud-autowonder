package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.jwt.*;
import com.aliyun.autowonder.auth.session.*;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.user.dto.LoginResponse;

import org.junit.jupiter.api.Test;

import java.util.*;

class FederationSessionLinkServiceTest {
    @Test
    void verifiedUpstreamLogoutRevokesOnlyItsProviderSessionsAndStoresHintsEncrypted() {
        Map<Object, Object> values = new HashMap<>();
        Map<String, Map<String, String>> hashes = new HashMap<>();
        RedisManager redis = mock(RedisManager.class);
        when(redis.get(any())).thenAnswer(call -> values.get(call.getArgument(0)));
        when(redis.set(any(), any(), anyInt()))
                .thenAnswer(
                        call -> {
                            values.put(call.getArgument(0), call.getArgument(1));
                            return true;
                        });
        when(redis.del(any()))
                .thenAnswer(call -> values.remove(call.getArgument(0)) == null ? 0L : 1L);
        when(redis.exists(anyString()))
                .thenAnswer(
                        call ->
                                values.containsKey(call.getArgument(0))
                                        || hashes.containsKey(call.getArgument(0)));
        when(redis.hset(anyString(), anyString(), anyString()))
                .thenAnswer(
                        call -> {
                            hashes.computeIfAbsent(call.getArgument(0), ignored -> new HashMap<>())
                                    .put(call.getArgument(1), call.getArgument(2));
                            return true;
                        });
        when(redis.hgetAll(anyString()))
                .thenAnswer(call -> hashes.getOrDefault(call.getArgument(0), Map.of()));
        var props = new JwtProperties(new org.springframework.mock.env.MockEnvironment());
        props.setSecret("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        JwtService jwt = new JwtService(props);
        SessionService sessions = new SessionService(redis);
        SecretCrypto keys = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
        FederationSessionLinkService links =
                new FederationSessionLinkService(redis, sessions, jwt, props, keys);
        LoginResponse first = linked(links, sessions, jwt, 7L, "local-a", "refresh-a");
        LoginResponse other = linked(links, sessions, jwt, 8L, "local-b", "refresh-b");
        Map<String, String> session = links.requireSession(first.getAccessToken());
        assertEquals("raw-id-token", links.idTokenHint(session));
        String stored = (String) values.get("federation:session:local-a");
        assertTrue(stored.contains("enc:v1:"));
        assertFalse(stored.contains("raw-id-token"));
        links.revoke(7L, "sid", "upstream-shared");
        assertNull(sessions.getUserIdByRefresh("refresh-a"));
        assertTrue(sessions.isFederatedSessionRevoked("local-a"));
        assertEquals(9L, sessions.getUserIdByRefresh("refresh-b"));
        assertFalse(sessions.isFederatedSessionRevoked("local-b"));
        assertThrows(
                com.aliyun.autowonder.common.error.BizException.class,
                () -> linked(links, sessions, jwt, 7L, "local-late", "refresh-late"));
        assertNull(sessions.getUserIdByRefresh("refresh-late"));
        assertEquals("8", links.requireSession(other.getAccessToken()).get("providerId"));
        links.renewSession("local-b");
        verify(redis)
                .setExpire(
                        "federation:session:local-b",
                        props.getRefreshTtlSeconds() + props.getAccessTtlSeconds());
    }

    private static LoginResponse linked(
            FederationSessionLinkService links,
            SessionService sessions,
            JwtService jwt,
            Long provider,
            String local,
            String refresh) {
        var payload = new TokenPayload(9L, null, local, AuthMethod.SSO);
        payload.setSessionId(local);
        var response = new LoginResponse(9L, jwt.signAccess(payload), refresh, null);
        sessions.storeRefresh(refresh, 9L, AuthMethod.SSO, 3600);
        sessions.linkFederatedSession(local, 9L, refresh, 3600);
        var ticket = new FederationTicket();
        ticket.setProviderId(provider);
        ticket.setIssuer("https://idp.test");
        ticket.setSessionAttributes(
                links.protect(
                        Map.of(
                                "sessionIndex",
                                "upstream-shared",
                                "upstreamSubject",
                                "member-9",
                                "idToken",
                                "raw-id-token")));
        links.link(ticket, response);
        return response;
    }
}
