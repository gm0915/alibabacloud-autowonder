package com.aliyun.autowonder.auth.session;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.redis.RedisManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Date;
import java.util.List;

class SessionServiceBranchTest {
    private RedisManager redis;
    private SessionService service;

    @BeforeEach
    void setUp() {
        redis = mock(RedisManager.class);
        service = new SessionService(redis);
    }

    @Test
    void storeRefreshDefaultsMethodAndUsesCurrentTimeWhenDateIsNull() {
        long before = System.currentTimeMillis();
        service.storeRefresh("rt-1", 42L, null, 300, null);
        long after = System.currentTimeMillis();

        ArgumentCaptor<java.io.Serializable> issued = ArgumentCaptor.forClass(java.io.Serializable.class);
        verify(redis).set(eq("auth:refresh:issued:rt-1"), issued.capture(), eq(300));
        long value = ((Number) issued.getValue()).longValue();
        assertTrue(value >= before && value <= after);
        verify(redis).set("auth:refresh:method:rt-1", "PASSWORD", 300);
        verify(redis).set("auth:refresh:rt-1", 42L, 300);
    }

    @Test
    void storeRefreshWithExplicitMethodAndDatePersistsBoth() {
        Date date = new Date(123456L);
        service.storeRefresh("rt-2", 42L, AuthMethod.DIRECTORY, 60, date);
        verify(redis).set("auth:refresh:issued:rt-2", 123456L, 60);
        verify(redis).set("auth:refresh:method:rt-2", "DIRECTORY", 60);
    }

    @Test
    void issuedAtReturnsNullForMissingAndDateForNumeric() {
        when(redis.get("auth:refresh:issued:rt-1")).thenReturn(null);
        assertNull(service.issuedAt("rt-1"));

        when(redis.get("auth:refresh:issued:rt-1")).thenReturn(9876L);
        assertEquals(new Date(9876L), service.issuedAt("rt-1"));
    }

    @Test
    void linkAndLookupFederatedSessionKeys() {
        service.linkFederatedSession("sid-1", 42L, "rt-1", 3600);
        verify(redis).set("auth:federated:binding:sid-1", "42|rt-1|3600", 3600);
        verify(redis).set("auth:refresh:sid:rt-1", "sid-1", 3600);

        when(redis.get("auth:refresh:sid:rt-1")).thenReturn("sid-1");
        assertEquals("sid-1", service.federatedSessionId("rt-1"));
    }

    @Test
    void isFederatedSessionRevokedIgnoresNullSessionId() {
        assertFalse(service.isFederatedSessionRevoked(null));
        verify(redis, never()).exists(anyString());

        when(redis.exists("auth:federated:revoked:sid-1")).thenReturn(true);
        assertTrue(service.isFederatedSessionRevoked("sid-1"));
    }

    @Test
    void revokeFederatedSessionIgnoresMissingMalformedOrForeignBindings() {
        service.revokeFederatedSession("sid-missing", 42L);
        verify(redis, never()).set(anyString(), any(), anyInt());

        when(redis.get("auth:federated:binding:sid-malformed")).thenReturn("42|rt-only");
        service.revokeFederatedSession("sid-malformed", 42L);
        verify(redis, never()).set(anyString(), any(), anyInt());

        when(redis.get("auth:federated:binding:sid-foreign")).thenReturn("99|rt-1|3600");
        service.revokeFederatedSession("sid-foreign", 42L);
        verify(redis, never()).set(anyString(), any(), anyInt());
        verify(redis, never()).del(any());

        when(redis.get("auth:federated:binding:sid-ok")).thenReturn("42|rt-ok|120");
        service.revokeFederatedSession("sid-ok", 42L);
        verify(redis).set("auth:federated:revoked:sid-ok", "1", 120);
        verify(redis).del("auth:refresh:rt-ok");
    }

    @Test
    void getAuthMethodByRefreshParsesStoredMethodWithPasswordFallback() {
        when(redis.get("auth:refresh:method:rt-1")).thenReturn("SSO");
        assertEquals(AuthMethod.SSO, service.getAuthMethodByRefresh("rt-1"));

        when(redis.get("auth:refresh:method:rt-2")).thenReturn(null);
        assertEquals(AuthMethod.PASSWORD, service.getAuthMethodByRefresh("rt-2"));

        when(redis.get("auth:refresh:method:rt-3")).thenReturn("unknown");
        assertEquals(AuthMethod.PASSWORD, service.getAuthMethodByRefresh("rt-3"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void extendRefreshSessionUsesFederationBindingTtlWhenAvailable() {
        when(redis.eval(anyString(), anyList(), anyList())).thenReturn(1L);
        when(redis.get("auth:refresh:sid:rt-1")).thenReturn("sid-1");
        when(redis.get("auth:federated:binding:sid-1")).thenReturn("42|rt-1|7200");

        assertEquals(SessionService.RenewalOutcome.EXTENDED, service.extendRefreshSession("rt-1", 3600));

        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<String>> args = ArgumentCaptor.forClass(List.class);
        verify(redis).eval(anyString(), keys.capture(), args.capture());
        assertEquals("auth:federated:binding:sid-1", keys.getValue().get(5));
        assertEquals(List.of("7200", "3600", "7200"), args.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void extendRefreshSessionFallsBackForMissingOrMalformedBinding() {
        when(redis.eval(anyString(), anyList(), anyList())).thenReturn(2L);
        when(redis.get("auth:refresh:sid:rt-1")).thenReturn("sid-1");
        when(redis.get("auth:federated:binding:sid-1")).thenReturn(null);
        assertEquals(SessionService.RenewalOutcome.THROTTLED, service.extendRefreshSession("rt-1", 3600));
        ArgumentCaptor<List<String>> args = ArgumentCaptor.forClass(List.class);
        verify(redis).eval(anyString(), anyList(), args.capture());
        assertEquals(List.of("7200", "3600", "3600"), args.getValue());

        reset(redis);
        when(redis.eval(anyString(), anyList(), anyList())).thenReturn(1L);
        when(redis.get("auth:refresh:sid:rt-1")).thenReturn(null);
        assertEquals(SessionService.RenewalOutcome.EXTENDED, service.extendRefreshSession("rt-1", 3600));
        ArgumentCaptor<List<String>> args2 = ArgumentCaptor.forClass(List.class);
        verify(redis).eval(anyString(), anyList(), args2.capture());
        assertEquals(List.of("7200", "3600", "3600"), args2.getValue());

        reset(redis);
        when(redis.eval(anyString(), anyList(), anyList())).thenReturn(null);
        when(redis.get("auth:refresh:sid:rt-1")).thenReturn("sid-1");
        when(redis.get("auth:federated:binding:sid-1")).thenReturn("broken");
        assertEquals(
                SessionService.RenewalOutcome.SESSION_MISSING,
                service.extendRefreshSession("rt-1", 3600));
    }

    @Test
    void revokeRefreshDeletesAllSessionMetadataKeys() {
        service.revokeRefresh("rt-1");
        verify(redis).del("auth:refresh:rt-1");
        verify(redis).del("auth:refresh:issued:rt-1");
        verify(redis).del("auth:refresh:method:rt-1");
        verify(redis).del("auth:refresh:renew:rt-1");
    }
}
