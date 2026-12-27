package com.aliyun.autowonder.websocket;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectoryLifecycleService;
import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.email.EmailVerificationPolicyService;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.websocket.Session;

class BrowserRealtimeSubscriberManagerBranchTest {
    private BrowserRealtimeSubscriberManager manager;
    private UserDao users;
    private EmailVerificationPolicyService emailPolicy;
    private DirectoryLifecycleService lifecycle;
    private SessionService sessions;

    @BeforeEach
    void setUp() {
        clearStaticMaps();
        manager = new BrowserRealtimeSubscriberManager(5_000L);
        users = mock(UserDao.class);
        emailPolicy = mock(EmailVerificationPolicyService.class);
        lifecycle = mock(DirectoryLifecycleService.class);
        sessions = mock(SessionService.class);
        ReflectionTestUtils.setField(manager, "users", users);
        ReflectionTestUtils.setField(manager, "emailPolicy", emailPolicy);
        ReflectionTestUtils.setField(manager, "lifecycle", lifecycle);
        ReflectionTestUtils.setField(manager, "sessions", sessions);
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
        clearStaticMaps();
    }

    @Test
    void nonPositiveSendTimeoutIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BrowserRealtimeSubscriberManager(0L));
        assertThrows(IllegalArgumentException.class, () -> new BrowserRealtimeSubscriberManager(-1L));
        new BrowserRealtimeSubscriberManager().shutdown();
    }

    @Test
    void accessFailureRejectsUnknownMissingAndInactiveUsers() {
        assertEquals("unknown user", manager.accessFailure(null));
        assertEquals(
                "unknown user",
                manager.accessFailure(
                        new BrowserRealtimeSubscriberManager.PrincipalInfo(100L, 0L)));

        when(users.findById(42L)).thenReturn(null);
        assertEquals(
                "unknown user",
                manager.accessFailure(
                        new BrowserRealtimeSubscriberManager.PrincipalInfo(100L, 42L)));

        UserDO deactivated = new UserDO();
        deactivated.setId(42L);
        deactivated.setStatus(1);
        when(users.findById(42L)).thenReturn(deactivated);
        assertEquals("account disabled", activePrincipalFailure());

        UserDO deleted = new UserDO();
        deleted.setId(42L);
        deleted.setStatus(0);
        deleted.setIsDeleted(1);
        when(users.findById(42L)).thenReturn(deleted);
        assertEquals("account disabled", activePrincipalFailure());
        verifyNoInteractions(sessions, lifecycle, emailPolicy);
    }

    @Test
    void accessFailureRejectsRevokedSessionsAndDirectoryLifecycleStates() {
        UserDO active = activeUser();
        when(users.findById(42L)).thenReturn(active);

        var withJti =
                new BrowserRealtimeSubscriberManager.PrincipalInfo(
                        100L, 42L, AuthMethod.PASSWORD, null, null, "jti-1");
        when(sessions.isBlacklisted("jti-1")).thenReturn(true);
        assertEquals("session revoked", manager.accessFailure(withJti));
        clearInvocations(sessions);

        var withSid =
                new BrowserRealtimeSubscriberManager.PrincipalInfo(
                        100L, 42L, AuthMethod.PASSWORD, null, "sid-1", null);
        when(sessions.isBlacklisted(anyString())).thenReturn(false);
        when(sessions.isFederatedSessionRevoked("sid-1")).thenReturn(true);
        assertEquals("session revoked", manager.accessFailure(withSid));
        verify(sessions, never()).isBlacklisted(anyString());

        when(sessions.isFederatedSessionRevoked("sid-1")).thenReturn(false);
        when(lifecycle.isSuspended(42L)).thenReturn(true);
        assertEquals("account disabled", manager.accessFailure(withSid));

        when(lifecycle.isSuspended(42L)).thenReturn(false);
        when(lifecycle.revoked(eq(42L), any())).thenReturn(true);
        assertEquals("account disabled", manager.accessFailure(withSid));

        when(lifecycle.revoked(eq(42L), any())).thenReturn(false);
        assertNull(manager.accessFailure(withSid));
    }

    @Test
    void accessFailureAppliesEmailVerificationOnlyToPasswordSessions() {
        when(users.findById(42L)).thenReturn(activeUser());
        when(lifecycle.isSuspended(42L)).thenReturn(false);
        when(lifecycle.revoked(eq(42L), any())).thenReturn(false);
        when(emailPolicy.requiresVerification(any())).thenReturn(true);

        var password =
                new BrowserRealtimeSubscriberManager.PrincipalInfo(
                        100L, 42L, AuthMethod.PASSWORD, new Date(), null, null);
        assertEquals("email verification required", manager.accessFailure(password));

        var sso =
                new BrowserRealtimeSubscriberManager.PrincipalInfo(
                        100L, 42L, AuthMethod.SSO, new Date(), null, null);
        assertNull(manager.accessFailure(sso));

        var directory =
                new BrowserRealtimeSubscriberManager.PrincipalInfo(
                        100L, 42L, AuthMethod.DIRECTORY, new Date(), null, null);
        assertNull(manager.accessFailure(directory));

        when(emailPolicy.requiresVerification(any())).thenReturn(false);
        assertNull(manager.accessFailure(password));

        var nullMethod =
                new BrowserRealtimeSubscriberManager.PrincipalInfo(
                        100L, 42L, null, null, null, null);
        assertEquals(AuthMethod.PASSWORD, nullMethod.getAuthMethod());
        assertNull(nullMethod.getSessionIssuedAt());
        assertNull(nullMethod.getSessionId());
        assertNull(nullMethod.getJti());
    }

    @Test
    void subscriptionCleanupAndEmptyChannelLookupAreSafe() {
        Session session = mock(Session.class);
        when(session.getId()).thenReturn("s1");
        manager.removeSubscription(session, "conversation:none");
        assertTrue(manager.getChannelSubscribers("conversation:none").isEmpty());
        manager.deliverToChannel("conversation:none", "frame");

        manager.addSubscription(session, "conversation:1");
        Set<Session> subscribers = manager.getChannelSubscribers("conversation:1");
        assertThrows(UnsupportedOperationException.class, subscribers::clear);

        assertTrue(manager.addSubscription(session, "conversation:2"));
        manager.removeSubscription(session, "conversation:1");
        manager.removeSubscription(session, "conversation:1");
        assertTrue(manager.getChannelSubscribers("conversation:1").isEmpty());
        assertFalse(manager.getChannelSubscribers("conversation:2").isEmpty());
    }

    @Test
    void closedMarkerAndClosedSessionsAreNotSentTo() {
        String closedKey = BrowserRealtimeSubscriberManager.class.getName() + ".closed";
        Session marked = mock(Session.class);
        when(marked.getId()).thenReturn("marked");
        when(marked.getUserProperties())
                .thenReturn(new ConcurrentHashMap<>(Map.of(closedKey, Boolean.TRUE)));
        when(marked.isOpen()).thenReturn(true);

        manager.deliverToSession(marked, "frame");
        verify(marked, never()).getAsyncRemote();

        Session closed = mock(Session.class);
        when(closed.getId()).thenReturn("closed");
        when(closed.getUserProperties()).thenReturn(new ConcurrentHashMap<>());
        when(closed.isOpen()).thenReturn(false);
        manager.recordPrincipal(closed, 100L, 42L);
        manager.deliverToSession(closed, "frame");
        assertNull(manager.getPrincipal(closed));
        verify(closed, never()).getAsyncRemote();

        Session nullProperties = mock(Session.class);
        when(nullProperties.getUserProperties()).thenReturn(null);
        manager.removeSession(nullProperties);
        verify(nullProperties, never()).getAsyncRemote();
    }

    private String activePrincipalFailure() {
        return manager.accessFailure(
                new BrowserRealtimeSubscriberManager.PrincipalInfo(100L, 42L));
    }

    private static UserDO activeUser() {
        UserDO user = new UserDO();
        user.setId(42L);
        user.setStatus(0);
        user.setIsDeleted(0);
        return user;
    }

    @SuppressWarnings("unchecked")
    private void clearStaticMaps() {
        try {
            for (String name :
                    new String[] {"SESSION_PRINCIPALS", "SESSION_CHANNELS", "CHANNEL_SESSIONS"}) {
                Field field = BrowserRealtimeSubscriberManager.class.getDeclaredField(name);
                field.setAccessible(true);
                ((ConcurrentHashMap<?, ?>) field.get(null)).clear();
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
