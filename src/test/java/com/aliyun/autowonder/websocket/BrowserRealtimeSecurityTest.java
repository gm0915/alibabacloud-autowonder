package com.aliyun.autowonder.websocket;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectoryLifecycleService;
import com.aliyun.autowonder.auth.directory.DirectoryWriteDao;
import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.jwt.TokenPayload;
import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.email.EmailVerificationPolicyService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.websocket.CloseReason;
import javax.websocket.RemoteEndpoint;
import javax.websocket.SendHandler;
import javax.websocket.SendResult;
import javax.websocket.Session;

class BrowserRealtimeSecurityTest {
    private AnnotationConfigApplicationContext context;
    private Object previousContext;
    private BrowserRealtimeSubscriberManager manager;
    private BrowserRealtimeEndpoint endpoint;
    private UserDao users;
    private UserDO user;
    private DirectoryWriteDao directory;
    private RedisManager redis;
    private EmailVerificationPolicyService email;
    private JwtService jwt;
    private Session socket;
    private List<String> sent;
    private List<SendHandler> completions;

    @BeforeEach
    void setUp() {
        previousContext = ReflectionTestUtils.getField(WsSpringContext.class, "context");
        users = mock(UserDao.class);
        user = new UserDO();
        user.setId(42L);
        user.setStatus(0);
        user.setIsDeleted(0);
        when(users.findById(42L)).thenReturn(user);
        directory = mock(DirectoryWriteDao.class);
        redis = mock(RedisManager.class);
        email = mock(EmailVerificationPolicyService.class);
        var properties = new JwtProperties(new MockEnvironment());
        properties.setSecret("websocket-security-test-key-at-least-thirty-two-bytes");
        jwt = new JwtService(properties);
        context = new AnnotationConfigApplicationContext();
        context.registerBean(UserDao.class, () -> users);
        context.registerBean(
                DirectoryLifecycleService.class, () -> new DirectoryLifecycleService(directory));
        context.registerBean(SessionService.class, () -> new SessionService(redis));
        context.registerBean(EmailVerificationPolicyService.class, () -> email);
        context.registerBean(JwtService.class, () -> jwt);
        context.registerBean(
                BrowserRealtimeAuthorizationService.class,
                () ->
                        new BrowserRealtimeAuthorizationService(
                                List.of(new NotificationRealtimeAuthorizationService())));
        context.registerBean(BrowserRealtimeSubscriberManager.class);
        context.refresh();
        new WsSpringContext().setApplicationContext(context);
        manager = context.getBean(BrowserRealtimeSubscriberManager.class);
        endpoint = new BrowserRealtimeEndpoint();
        socket = mock(Session.class);
        when(socket.getId()).thenReturn("security-session");
        when(socket.isOpen()).thenReturn(true);
        when(socket.getUserProperties()).thenReturn(new ConcurrentHashMap<>());
        var remote = mock(RemoteEndpoint.Async.class);
        when(socket.getAsyncRemote()).thenReturn(remote);
        sent = new ArrayList<>();
        completions = new ArrayList<>();
        doAnswer(
                        invocation -> {
                            sent.add(invocation.getArgument(0));
                            completions.add(invocation.getArgument(1));
                            return null;
                        })
                .when(remote)
                .sendText(anyString(), any(SendHandler.class));
    }

    @AfterEach
    void tearDown() {
        endpoint.onClose(socket);
        context.close();
        ReflectionTestUtils.setField(WsSpringContext.class, "context", previousContext);
    }

    private void authenticate(AuthMethod method) {
        var payload = new TokenPayload(42L, 100L, "browser-jti", method);
        payload.setSessionId("browser-sid");
        payload.setSessionIssuedAt(new Date(1000));
        endpoint.onMessage(
                JSON.toJSONString(Map.of("type", "auth", "token", jwt.signAccess(payload))),
                socket);
    }

    private void subscribe(String channel) {
        endpoint.onMessage(
                JSON.toJSONString(Map.of("type", "subscribe", "channel", channel)), socket);
    }

    private void revoke(String reason) {
        switch (reason) {
            case "SUSPENDED" -> when(directory.suspensionCount(42L)).thenReturn(1);
            // A newly minted JWT still inherits its original authentication time.
            case "CUTOFF" -> when(directory.revokedAt(42L)).thenReturn(new Date(2000));
            case "SID" -> when(redis.exists("auth:federated:revoked:browser-sid")).thenReturn(true);
            case "JTI" -> when(redis.exists("jwt:blacklist:browser-jti")).thenReturn(true);
            case "DELETED" -> when(users.findById(42L)).thenReturn(null);
            case "PENDING" -> user.setStatus(2);
            default -> throw new AssertionError(reason);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = AuthMethod.class,
            names = {"SSO", "DIRECTORY"})
    void enterpriseSessionAuthenticatesSubscribesAndReceivesWithForcedPlatformEmailVerification(
            AuthMethod method) throws Exception {
        when(email.requiresVerification(user)).thenReturn(true);
        authenticate(method);
        assertNotNull(manager.getPrincipal(socket));
        subscribe("notification:100:42");
        manager.deliverToChannel("notification:100:42", "enterprise-frame");
        assertEquals(List.of("enterprise-frame"), sent);
        verify(socket, never()).close(any(CloseReason.class));
        verify(email, never()).requiresVerification(user);
    }

    @Test
    void passwordSessionStillRequiresPlatformEmailVerificationAtHandshake() throws Exception {
        when(email.requiresVerification(user)).thenReturn(true);
        authenticate(AuthMethod.PASSWORD);
        assertNull(manager.getPrincipal(socket));
        verify(socket).close(any(CloseReason.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "CUTOFF", "SID", "JTI", "DELETED", "PENDING"})
    void revokedIdentityCannotCompleteHandshake(String reason) throws Exception {
        revoke(reason);
        authenticate(AuthMethod.SSO);
        assertNull(manager.getPrincipal(socket));
        verify(socket).close(any(CloseReason.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "CUTOFF", "SID", "JTI", "DELETED", "PENDING"})
    void establishedSessionCannotSubscribeAfterIdentityRevocation(String reason) {
        authenticate(AuthMethod.SSO);
        assertNotNull(manager.getPrincipal(socket));
        revoke(reason);
        subscribe("notification:100:42");
        assertTrue(manager.getChannelSubscribers("notification:100:42").isEmpty());
        assertNull(manager.getPrincipal(socket));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "CUTOFF", "SID", "JTI", "DELETED", "PENDING"})
    void alreadyQueuedFrameIsRecheckedBeforeActualSendAfterRevocation(String reason) {
        authenticate(AuthMethod.SSO);
        subscribe("notification:100:42");
        manager.deliverToChannel("notification:100:42", "first");
        manager.deliverToChannel("notification:100:42", "queued-before-revocation");
        revoke(reason);
        completions.get(0).onResult(new SendResult());
        manager.deliverToSession(socket, "late-broadcast");
        assertEquals(List.of("first"), sent);
        assertNull(manager.getPrincipal(socket));
        assertTrue(manager.getChannelSubscribers("notification:100:42").isEmpty());
    }

    @Test
    void passwordQueuedFrameIsStoppedWhenEmailPolicyChanges() {
        authenticate(AuthMethod.PASSWORD);
        subscribe("notification:100:42");
        manager.deliverToChannel("notification:100:42", "first");
        manager.deliverToChannel("notification:100:42", "queued");
        when(email.requiresVerification(user)).thenReturn(true);
        completions.get(0).onResult(new SendResult());
        assertEquals(List.of("first"), sent);
        assertNull(manager.getPrincipal(socket));
    }

    @Test
    void passwordSessionCannotAddSubscriptionAfterEmailPolicyChanges() throws Exception {
        authenticate(AuthMethod.PASSWORD);
        when(email.requiresVerification(user)).thenReturn(true);
        subscribe("notification:100:42");
        assertTrue(manager.getChannelSubscribers("notification:100:42").isEmpty());
        assertNull(manager.getPrincipal(socket));
        verify(socket, never()).close(any(CloseReason.class));
    }

    @Test
    void emailPolicyChangeSubscriptionDenialKeepsExistingWebSocketOpen() throws Exception {
        authenticate(AuthMethod.PASSWORD);
        subscribe("notification:100:42");
        manager.deliverToChannel("notification:100:42", "before-policy-change");
        when(email.requiresVerification(user)).thenReturn(true);

        subscribe("notification:200:42");

        assertTrue(manager.getChannelSubscribers("notification:200:42").isEmpty());
        assertNull(manager.getPrincipal(socket));
        verify(socket, never()).close(any(CloseReason.class));
    }

    @Test
    void unrelatedSidRevocationAndOtherChannelNamesDoNotChangeCurrentIdentityOrPermissions() {
        when(redis.exists("auth:federated:revoked:other-sid")).thenReturn(true);
        authenticate(AuthMethod.SSO);
        subscribe("notification:100:99");
        subscribe("notification:200:42");
        assertTrue(manager.getChannelSubscribers("notification:100:99").isEmpty());
        assertTrue(manager.getChannelSubscribers("notification:200:42").isEmpty());
        subscribe("notification:100:42");
        manager.deliverToChannel("notification:100:42", "current-session");
        assertEquals(List.of("current-session"), sent);
    }

    @Test
    void directSendWithoutAuthenticatedPrincipalNeverWritesToSocket() {
        manager.deliverToSession(socket, "unauthenticated-broadcast");
        assertTrue(sent.isEmpty());
    }
}
