package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectoryLifecycleService;
import com.aliyun.autowonder.auth.federation.dto.FederatedIdentityVO;
import com.aliyun.autowonder.auth.federation.dto.SsoBindRequest;
import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.auth.session.SessionIssuanceService;
import com.aliyun.autowonder.common.crypto.PasswordEncoderUtil;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.dto.LoginResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;

class FederatedIdentityServiceBranchTest {
    private static final Long USER = 10000L;
    private static final Long OTHER_USER = 10001L;
    private static final Long PROVIDER_ID = 7L;
    private static final String ISSUER = "https://idp.test/tenant";
    private static final String SUBJECT = "tenant:object-42";

    private FederatedIdentityDao identityDao;
    private FederationConnectionDao connectionDao;
    private FederationRegistryService registryService;
    private UserDao userDao;
    private FederationStateStore stateStore;
    private SessionIssuanceService sessionIssuanceService;
    private SsoIdentityAttributeSyncService attributeSyncService;
    private FederatedIdentityService service;

    @BeforeEach
    void setUp() {
        identityDao = mock(FederatedIdentityDao.class);
        connectionDao = mock(FederationConnectionDao.class);
        registryService = mock(FederationRegistryService.class);
        when(registryService.requireEnabledConnectionState(PROVIDER_ID))
                .thenReturn(connection());
        userDao = mock(UserDao.class);
        stateStore = mock(FederationStateStore.class);
        sessionIssuanceService = mock(SessionIssuanceService.class);
        attributeSyncService = mock(SsoIdentityAttributeSyncService.class);
        service =
                new FederatedIdentityService(
                        identityDao,
                        connectionDao,
                        registryService,
                        userDao,
                        stateStore,
                        sessionIssuanceService,
                        attributeSyncService);
        FederationAuthenticationTransaction transaction =
                mock(FederationAuthenticationTransaction.class);
        when(transaction.execute(any()))
                .thenAnswer(
                        invocation ->
                                ((java.util.function.Supplier<?>) invocation.getArgument(0))
                                        .get());
        service.setAuthenticationTransaction(transaction);
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(connection());
    }

    @Test
    void bindWithCredentialsRejectsMissingOrNonBindingTickets() {
        assertEquals(
                "36012",
                assertThrows(
                                BizException.class,
                                () -> service.bindWithCredentials(null))
                        .getCode());
        SsoBindRequest request = request("ticket-1", "alice", "secret");
        when(stateStore.readTicket("ticket-1")).thenReturn(ticket(FederationTicket.Purpose.LOGIN));
        assertEquals(
                "36012",
                assertThrows(BizException.class, () -> service.bindWithCredentials(request))
                        .getCode());
        verifyNoInteractions(userDao);
    }

    @Test
    void bindWithCredentialsRejectsBlankUserMissingHashAndWrongPassword() {
        when(stateStore.readTicket("ticket-1")).thenReturn(ticket(FederationTicket.Purpose.BINDING));

        assertCode(
                "10401",
                () -> service.bindWithCredentials(request("ticket-1", "   ", "secret")));
        verify(userDao, never()).findByUsername(anyString());

        UserDO noHash = user(null, 0);
        when(userDao.findByUsername("alice")).thenReturn(noHash);
        when(userDao.lockById(USER)).thenReturn(noHash);
        assertCode(
                "10401",
                () -> service.bindWithCredentials(request("ticket-1", "alice", "secret")));

        UserDO user = user(PasswordEncoderUtil.encode("right-secret"), 0);
        when(userDao.findByUsername("alice")).thenReturn(user);
        when(userDao.lockById(USER)).thenReturn(user);
        assertCode(
                "10401",
                () -> service.bindWithCredentials(request("ticket-1", "alice", "wrong")));
        verify(stateStore, never()).deleteTicket(anyString());
    }

    @Test
    void bindWithCredentialsConsumesTicketAndIssuesSessionWithOptionalDate() {
        UserDO user = user(PasswordEncoderUtil.encode("secret"), 0);
        when(userDao.findByUsername("alice")).thenReturn(user);
        when(userDao.lockById(USER)).thenReturn(user);
        when(stateStore.readTicket("ticket-1")).thenReturn(ticket(FederationTicket.Purpose.BINDING));
        LoginResponse plain = new LoginResponse(USER, "access", "refresh", null);
        when(sessionIssuanceService.issue(user)).thenReturn(plain);

        assertSame(plain, service.bindWithCredentials(request("ticket-1", " alice ", "secret")));

        verify(stateStore).deleteTicket("ticket-1");
        verify(attributeSyncService).syncFeishu(eq(USER), any(FederationConnectionDO.class), any());
        verify(sessionIssuanceService).issue(user);

        FederationTicket dated = ticket(FederationTicket.Purpose.BINDING);
        dated.setAuthenticatedAtMillis(5000L);
        when(stateStore.readTicket("ticket-2")).thenReturn(dated);
        LoginResponse datedResponse = new LoginResponse(USER, "access2", "refresh2", null);
        when(sessionIssuanceService.issue(user, AuthMethod.PASSWORD, new Date(5000L)))
                .thenReturn(datedResponse);

        assertSame(
                datedResponse,
                service.bindWithCredentials(request("ticket-2", "alice", "secret")));
        verify(sessionIssuanceService).issue(user, AuthMethod.PASSWORD, new Date(5000L));
    }

    @Test
    void bindWithCredentialsRejectsSuspendedOrRevokedDirectoryUsers() {
        UserDO user = user(PasswordEncoderUtil.encode("secret"), 0);
        when(userDao.findByUsername("alice")).thenReturn(user);
        when(userDao.lockById(USER)).thenReturn(user);
        when(stateStore.readTicket("ticket-1")).thenReturn(ticket(FederationTicket.Purpose.BINDING));
        DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
        ReflectionTestUtils.setField(service, "directoryLifecycle", lifecycle);

        when(lifecycle.isSuspended(USER)).thenReturn(true);
        assertCode(
                "36007",
                () -> service.bindWithCredentials(request("ticket-1", "alice", "secret")));
        verify(stateStore, never()).deleteTicket(anyString());

        when(lifecycle.isSuspended(USER)).thenReturn(false);
        when(lifecycle.revoked(eq(USER), any())).thenReturn(true);
        assertCode(
                "36007",
                () -> service.bindWithCredentials(request("ticket-1", "alice", "secret")));
    }

    @Test
    void claimValidatesTicketAndFreshDirectoryState() {
        assertCode("36012", () -> service.claim(USER, "missing"));

        when(stateStore.readTicket("ticket-1")).thenReturn(ticket(FederationTicket.Purpose.BINDING));
        DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
        ReflectionTestUtils.setField(service, "directoryLifecycle", lifecycle);
        when(userDao.lockById(USER)).thenReturn(user(null, 0));
        when(lifecycle.isSuspended(USER)).thenReturn(true);
        assertCode("36007", () -> service.claim(USER, "ticket-1"));
        verify(identityDao, never()).insert(any());

        when(lifecycle.isSuspended(USER)).thenReturn(false);
        when(lifecycle.revoked(eq(USER), any())).thenReturn(true);
        assertCode("36007", () -> service.claim(USER, "ticket-1"));
    }

    @Test
    void claimBindsIdentityAndReturnsProviderView() {
        when(stateStore.readTicket("ticket-1")).thenReturn(ticket(FederationTicket.Purpose.BINDING));
        UserDO user = user(null, 0);
        when(userDao.lockById(USER)).thenReturn(user);
        when(identityDao.findBinding(PROVIDER_ID, ISSUER, SUBJECT)).thenReturn(null);

        FederatedIdentityVO result = service.claim(USER, "ticket-1");

        assertEquals(PROVIDER_ID, result.getProviderId());
        assertEquals("Provider", result.getProviderName());
        assertEquals("OIDC", result.getProtocol());
        assertEquals(ISSUER, result.getIssuer());
        verify(identityDao).insert(any());
        verify(stateStore).deleteTicket("ticket-1");
        verify(attributeSyncService).syncFeishu(eq(USER), any(FederationConnectionDO.class), any());
    }

    @Test
    void createBindingRejectsMissingUserAndRespectsExistingOwnership() {
        assertCode("36012", () -> service.createBinding(identity(), null));

        FederatedIdentityDO existing = binding(5L, USER);
        when(identityDao.findBinding(PROVIDER_ID, ISSUER, SUBJECT)).thenReturn(existing);
        assertSame(existing, service.createBinding(identity(), USER));
        verify(identityDao, never()).insert(any());

        when(identityDao.findBinding(PROVIDER_ID, ISSUER, SUBJECT))
                .thenReturn(binding(5L, OTHER_USER));
        assertCode("36006", () -> service.createBinding(identity(), USER));
    }

    @Test
    void activeUserAndDisplayUsernameBoundaries() {
        assertCode("36007", () -> FederatedIdentityService.requireActiveUser(null));
        assertCode("36007", () -> FederatedIdentityService.requireActiveUser(user(null, 1)));
        assertCode("37012", () -> FederatedIdentityService.requireActiveUser(user(null, 2)));
        assertDoesNotThrow(() -> FederatedIdentityService.requireActiveUser(user(null, 0)));

        assertNull(FederatedIdentityService.displayUsername(null));
        assertNull(FederatedIdentityService.displayUsername("   "));
        assertNull(FederatedIdentityService.displayUsername("a".repeat(257)));
        assertNull(FederatedIdentityService.displayUsername("bad\nname"));
        assertEquals("alice", FederatedIdentityService.displayUsername("  alice  "));
        assertEquals(256, FederatedIdentityService.displayUsername("a".repeat(256)).length());
    }

    private static void assertCode(String code, Runnable action) {
        assertEquals(code, assertThrows(BizException.class, action::run).getCode());
    }

    private static SsoBindRequest request(String ticket, String username, String password) {
        SsoBindRequest request = new SsoBindRequest();
        request.setTicket(ticket);
        request.setUsername(username);
        request.setPassword(password);
        return request;
    }

    private static FederationTicket ticket(FederationTicket.Purpose purpose) {
        FederationTicket ticket = new FederationTicket();
        ticket.setPurpose(purpose);
        ticket.setProviderId(PROVIDER_ID);
        ticket.setIssuer(ISSUER);
        ticket.setSubject(SUBJECT);
        ticket.setDisplayName("Alice Zhang");
        ticket.setEmail("alice@corp.example.com");
        ticket.setAuthenticationVersion(1L);
        return ticket;
    }

    private static ExternalIdentity identity() {
        return new ExternalIdentity(
                PROVIDER_ID, ISSUER, SUBJECT, "Alice Zhang", "alice@corp.example.com");
    }

    private static FederationConnectionDO connection() {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(PROVIDER_ID);
        connection.setName("Provider");
        connection.setProtocol("OIDC");
        connection.setAuthenticationVersion(1L);
        return connection;
    }

    private static FederatedIdentityDO binding(Long id, Long userId) {
        FederatedIdentityDO binding = new FederatedIdentityDO();
        binding.setId(id);
        binding.setProviderId(PROVIDER_ID);
        binding.setIssuer(ISSUER);
        binding.setSubject(SUBJECT);
        binding.setUserId(userId);
        return binding;
    }

    private static UserDO user(String passwordHash, int status) {
        UserDO user = new UserDO();
        user.setId(USER);
        user.setUsername("alice");
        user.setPasswordHash(passwordHash);
        user.setStatus(status);
        return user;
    }
}
