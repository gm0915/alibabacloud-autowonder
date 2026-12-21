package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectoryLifecycleService;
import com.aliyun.autowonder.auth.directory.DirectoryLoginIdentityResolver;
import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.auth.session.SessionIssuanceService;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.dto.LoginResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Date;
import java.util.Map;

class FederationLoginServiceBranchTest {
    private static final Long PROVIDER_ID = 7L;
    private static final Long USER = 10000L;
    private static final String BASE_URL = "https://aw.example.com";

    private FederationRegistryService registryService;
    private FederatedIdentityService identityService;
    private FederationStateStore stateStore;
    private UserDao userDao;
    private SessionIssuanceService sessionIssuanceService;
    private PlatformBrandingService brandingService;
    private FederationProtocolAdapter adapter;
    private SsoAccountProvisioningService provisioningService;
    private SsoIdentityAttributeSyncService attributeSyncService;
    private FederationSessionLinkService sessionLinks;
    private FederationLoginService service;

    @BeforeEach
    void setUp() {
        registryService = mock(FederationRegistryService.class);
        identityService = mock(FederatedIdentityService.class);
        stateStore = mock(FederationStateStore.class);
        userDao = mock(UserDao.class);
        sessionIssuanceService = mock(SessionIssuanceService.class);
        brandingService = mock(PlatformBrandingService.class);
        adapter = mock(FederationProtocolAdapter.class);
        provisioningService = mock(SsoAccountProvisioningService.class);
        attributeSyncService = mock(SsoIdentityAttributeSyncService.class);
        sessionLinks = mock(FederationSessionLinkService.class);
        when(brandingService.effectivePublicBaseUrl()).thenReturn(BASE_URL);
        when(registryService.adapterFor(any())).thenReturn(adapter);
        service =
                new FederationLoginService(
                        registryService,
                        identityService,
                        stateStore,
                        userDao,
                        sessionIssuanceService,
                        brandingService,
                        new FederationProperties(),
                        provisioningService,
                        attributeSyncService);
        FederationAuthenticationTransaction transaction =
                mock(FederationAuthenticationTransaction.class);
        when(transaction.execute(any()))
                .thenAnswer(
                        invocation ->
                                ((java.util.function.Supplier<?>) invocation.getArgument(0))
                                        .get());
        service.setAuthenticationTransaction(transaction);
        service.setSessionLinks(sessionLinks);
    }

    @Test
    void startLoginRejectsNonBrowserProtocolsAndSanitizesReturnPath() {
        when(registryService.requireEnabledConnection(PROVIDER_ID))
                .thenReturn(connection(PROVIDER_ID, "LDAP"));
        assertCode("36002", () -> service.startLogin(PROVIDER_ID));

        FederationConnectionDO oidc = connection(PROVIDER_ID, "OIDC");
        when(registryService.requireEnabledConnection(PROVIDER_ID)).thenReturn(oidc);
        when(adapter.buildAuthorizationRedirect(eq(oidc), anyString(), anyString()))
                .thenAnswer(
                        invocation ->
                                new AuthorizationRedirect(
                                        "https://idp.test/authorize",
                                        Map.of(
                                                "nonce", "nonce-1",
                                                "codeVerifier", "verifier-1",
                                                "requestId", "request-1")));

        String url = service.startLogin(PROVIDER_ID, "/workspaces/1");

        assertEquals("https://idp.test/authorize", url);
        ArgumentCaptor<FederationLoginState> state =
                ArgumentCaptor.forClass(FederationLoginState.class);
        verify(stateStore).saveLoginState(anyString(), state.capture(), eq(600));
        assertEquals(FederationLoginState.Purpose.LOGIN, state.getValue().getPurpose());
        assertEquals("/workspaces/1", state.getValue().getReturnPath());
        assertEquals("nonce-1", state.getValue().getNonce());
        assertEquals("verifier-1", state.getValue().getCodeVerifier());
        assertEquals("request-1", state.getValue().getRequestId());
        assertEquals(1L, state.getValue().getConfigurationVersion());

        service.startBinding(USER, PROVIDER_ID);
        ArgumentCaptor<FederationLoginState> binding =
                ArgumentCaptor.forClass(FederationLoginState.class);
        verify(stateStore, times(2))
                .saveLoginState(anyString(), binding.capture(), anyInt());
        assertEquals(
                FederationLoginState.Purpose.BINDING,
                binding.getAllValues().get(1).getPurpose());
        assertEquals(USER, binding.getAllValues().get(1).getBindUserId());
    }

    @Test
    void workbenchBrowserAndLoginTestRejectWrongProtocols() {
        when(registryService.requireEnabledConnection(PROVIDER_ID))
                .thenReturn(connection(PROVIDER_ID, "OIDC"));
        assertCode("36002", () -> service.startWorkbenchBrowser(PROVIDER_ID, null));

        FederationConnectionDO wecom = connection(PROVIDER_ID, "WECOM");
        when(registryService.requireEnabledConnection(PROVIDER_ID)).thenReturn(wecom);
        when(adapter.buildAuthorizationRedirect(eq(wecom), anyString(), anyString()))
                .thenReturn(new AuthorizationRedirect("https://wecom.test/auth", Map.of()));
        assertEquals(
                "https://wecom.test/auth",
                service.startWorkbenchBrowser(PROVIDER_ID, "/home"));
        assertTrue(wecom.getProtocolConfig().contains("workbench"));
        ArgumentCaptor<FederationLoginState> state =
                ArgumentCaptor.forClass(FederationLoginState.class);
        verify(stateStore).saveLoginState(anyString(), state.capture(), anyInt());
        assertEquals("/home", state.getValue().getReturnPath());

        when(registryService.requireConnectionForTest(PROVIDER_ID))
                .thenReturn(connection(PROVIDER_ID, "LDAP"));
        assertCode("36002", () -> service.beginLoginTest(PROVIDER_ID, 99L));

        FederationConnectionDO oidc = connection(PROVIDER_ID, "OIDC");
        when(registryService.requireConnectionForTest(PROVIDER_ID)).thenReturn(oidc);
        when(adapter.buildAuthorizationRedirect(eq(oidc), anyString(), anyString()))
                .thenReturn(new AuthorizationRedirect("https://idp.test/auth", Map.of()));
        service.beginLoginTest(PROVIDER_ID, 99L);
        ArgumentCaptor<FederationLoginState> testState =
                ArgumentCaptor.forClass(FederationLoginState.class);
        verify(stateStore, times(2))
                .saveLoginState(anyString(), testState.capture(), anyInt());
        assertEquals(
                FederationLoginState.Purpose.TEST_LOGIN,
                testState.getAllValues().get(1).getPurpose());
        assertEquals(99L, testState.getAllValues().get(1).getBindUserId());
    }

    @Test
    void handleCallbackRejectsLogoutPurposeWrongProviderAndVersionMismatch() {
        when(stateStore.consumeLoginState("logout"))
                .thenReturn(state(FederationLoginState.Purpose.LOGOUT, 7L, 1L, null, null));
        assertCode("36005", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "logout")));

        when(stateStore.consumeLoginState("wrong-provider"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 8L, 1L, null, null));
        assertCode(
                "36005",
                () -> service.handleCallback(PROVIDER_ID, Map.of("state", "wrong-provider")));

        when(stateStore.consumeLoginState("stale"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 7L, 2L, null, null));
        when(registryService.requireEnabledConnection(PROVIDER_ID))
                .thenReturn(connection(PROVIDER_ID, "OIDC"));
        assertCode("36005", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "stale")));

        when(stateStore.consumeLoginState("legacy"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 7L, null, null, null));
        assertCode("36005", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "legacy")));
    }

    @Test
    void testLoginCallbackValidatesIdentityAndMarksTested() {
        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        when(registryService.requireConnectionForTest(PROVIDER_ID)).thenReturn(conn);
        when(stateStore.consumeLoginState("no-bind"))
                .thenReturn(state(FederationLoginState.Purpose.TEST_LOGIN, 7L, 1L, null, null));
        assertCode("36005", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "no-bind")));

        when(stateStore.consumeLoginState("version"))
                .thenReturn(state(FederationLoginState.Purpose.TEST_LOGIN, 7L, 2L, 5L, null));
        assertCode("36005", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "version")));

        when(stateStore.consumeLoginState("null-identity"))
                .thenReturn(state(FederationLoginState.Purpose.TEST_LOGIN, 7L, 1L, 5L, null));
        when(adapter.verifyCallback(eq(conn), any(), anyMap())).thenReturn(null);
        assertCode(
                "36003",
                () -> service.handleCallback(PROVIDER_ID, Map.of("state", "null-identity")));

        when(stateStore.consumeLoginState("blank-subject"))
                .thenReturn(state(FederationLoginState.Purpose.TEST_LOGIN, 7L, 1L, 5L, null));
        when(adapter.verifyCallback(eq(conn), any(), anyMap()))
                .thenReturn(identity(PROVIDER_ID, "  "));
        assertCode(
                "36003",
                () -> service.handleCallback(PROVIDER_ID, Map.of("state", "blank-subject")));

        when(stateStore.consumeLoginState("wrong-provider-identity"))
                .thenReturn(state(FederationLoginState.Purpose.TEST_LOGIN, 7L, 1L, 5L, null));
        when(adapter.verifyCallback(eq(conn), any(), anyMap()))
                .thenReturn(identity(8L, "alice"));
        assertCode(
                "36003",
                () ->
                        service.handleCallback(
                                PROVIDER_ID, Map.of("state", "wrong-provider-identity")));

        when(stateStore.consumeLoginState("ok"))
                .thenReturn(state(FederationLoginState.Purpose.TEST_LOGIN, 7L, 1L, 5L, null));
        when(adapter.verifyCallback(eq(conn), any(), anyMap()))
                .thenReturn(identity(PROVIDER_ID, "alice"));

        String result = service.handleCallback(PROVIDER_ID, Map.of("state", "ok"));

        assertEquals("/workspaces/branding?tab=enterprise-sso&verified=7", result);
        verify(registryService).markLoginTested(PROVIDER_ID, 1L, 5L);

        ArgumentCaptor<Map<String, String>> attributes = mapCaptor();
        verify(adapter, atLeastOnce()).verifyCallback(eq(conn), any(), attributes.capture());
        assertEquals("request-1", attributes.getValue().get("requestId"));
    }

    @Test
    void idpInitiatedFlowRequiresExplicitFlagAndSamlProtocol() {
        when(registryService.requireEnabledConnection(PROVIDER_ID))
                .thenReturn(connection(PROVIDER_ID, "OIDC"));
        assertCode("36005", () -> service.handleIdpInitiated(PROVIDER_ID, Map.of()));

        FederationConnectionDO samlDisabled = connection(PROVIDER_ID, "SAML2");
        when(registryService.requireEnabledConnection(PROVIDER_ID)).thenReturn(samlDisabled);
        assertCode("36005", () -> service.handleIdpInitiated(PROVIDER_ID, Map.of()));

        FederationConnectionDO samlEnabled = connection(PROVIDER_ID, "SAML2");
        samlEnabled.setProtocolConfig("{\"samlIdpInitiatedEnabled\":\"true\"}");
        when(registryService.requireEnabledConnection(PROVIDER_ID)).thenReturn(samlEnabled);
        when(registryService.requireEnabledConnectionState(PROVIDER_ID))
                .thenReturn(samlEnabled);
        ExternalIdentity identity = identity(PROVIDER_ID, "alice");
        when(adapter.verifyCallback(eq(samlEnabled), any(), anyMap())).thenReturn(identity);
        FederatedIdentityDO binding = binding(USER);
        when(identityService.findBinding(identity)).thenReturn(binding);
        when(userDao.lockById(USER)).thenReturn(activeUser());

        String result = service.handleIdpInitiated(PROVIDER_ID, Map.of("SAMLResponse", "x"));

        assertTrue(result.startsWith("/sso/complete?ticket="));
        verify(adapter)
                .verifyCallback(
                        eq(samlEnabled),
                        any(FederationCallbackContext.class),
                        eq(Map.of("idpInitiated", "true")));
        verify(identityService).touchLogin(binding, identity);
        verify(attributeSyncService).syncProfile(USER, identity);
        verify(attributeSyncService).syncFeishu(USER, samlEnabled, identity);
    }

    @Test
    void bindingFlowCreatesBindingAndRequiresActiveUser() {
        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        when(registryService.requireEnabledConnection(PROVIDER_ID)).thenReturn(conn);
        when(registryService.requireEnabledConnectionState(PROVIDER_ID)).thenReturn(conn);
        when(stateStore.consumeLoginState("bind"))
                .thenReturn(state(FederationLoginState.Purpose.BINDING, 7L, 1L, USER, "/next"));
        ExternalIdentity identity = identity(PROVIDER_ID, "alice");
        when(adapter.verifyCallback(eq(conn), any(), anyMap())).thenReturn(identity);
        when(userDao.lockById(USER)).thenReturn(activeUser());

        String result = service.handleCallback(PROVIDER_ID, Map.of("state", "bind"));

        assertEquals("/sso/complete?bound=1&next=%2Fnext", result);
        verify(identityService).createBinding(identity, USER);
        verify(attributeSyncService).syncFeishu(USER, conn, identity);

        when(userDao.lockById(USER)).thenReturn(disabledUser());
        assertCode(
                "36007",
                () -> service.handleCallback(PROVIDER_ID, Map.of("state", "bind")));
    }

    @Test
    void existingBindingTouchesLoginAndIssuesLoginTicket() {
        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        stubCallback(conn, state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        ExternalIdentity identity =
                new ExternalIdentity(
                        PROVIDER_ID,
                        "https://idp.test",
                        "alice",
                        "Alice",
                        "alice@example.com",
                        null,
                        "alice",
                        Map.of("authIssuedAt", "12345"));
        when(adapter.verifyCallback(eq(conn), any(), anyMap())).thenReturn(identity);
        FederatedIdentityDO binding = binding(USER);
        when(identityService.findBinding(identity)).thenReturn(binding);
        when(userDao.lockById(USER)).thenReturn(activeUser());

        String result = service.handleCallback(PROVIDER_ID, Map.of("state", "s1"));

        assertTrue(result.startsWith("/sso/complete?ticket="));
        verify(identityService).touchLogin(binding, identity);
        verify(attributeSyncService).syncProfile(USER, identity);
        verify(attributeSyncService).syncFeishu(USER, conn, identity);
        ArgumentCaptor<FederationTicket> ticket = ArgumentCaptor.forClass(FederationTicket.class);
        verify(stateStore).saveTicket(anyString(), ticket.capture(), eq(300));
        assertEquals(FederationTicket.Purpose.LOGIN, ticket.getValue().getPurpose());
        assertEquals(USER, ticket.getValue().getUserId());
        assertEquals(1L, ticket.getValue().getAuthenticationVersion());
        assertEquals("alice", ticket.getValue().getSubject());

        when(userDao.lockById(USER)).thenReturn(null);
        assertCode("36007", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "s1")));
    }

    @Test
    void provisioningCreatesAccountOrRecoversFromRace() {
        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        conn.setAutoProvision(1);
        stubCallback(conn, state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        ExternalIdentity identity = identity(PROVIDER_ID, "alice");
        when(adapter.verifyCallback(eq(conn), any(), anyMap())).thenReturn(identity);
        FederatedIdentityDO created = binding(USER);
        when(identityService.findBinding(identity)).thenReturn(null);
        when(provisioningService.provision(identity, conn))
                .thenReturn(new SsoAccountProvisioningService.ProvisionOutcome(created, true));

        String result = service.handleCallback(PROVIDER_ID, Map.of("state", "s1"));

        assertTrue(result.startsWith("/sso/complete?ticket="));
        verify(identityService, never()).touchLogin(any(), any());
        verify(attributeSyncService).syncFeishu(USER, conn, identity);

        clearInvocations(identityService, attributeSyncService);
        when(stateStore.consumeLoginState("s1"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        when(identityService.findBinding(identity)).thenReturn(null, created);
        when(provisioningService.provision(identity, conn))
                .thenThrow(
                        new SsoAccountProvisioningService.ProvisionRaceException(
                                new RuntimeException("race")));
        when(userDao.lockById(USER)).thenReturn(activeUser());

        String raced = service.handleCallback(PROVIDER_ID, Map.of("state", "s1"));

        assertTrue(raced.startsWith("/sso/complete?ticket="));
        verify(identityService).touchLogin(created, identity);

        clearInvocations(identityService);
        when(stateStore.consumeLoginState("s1"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        when(identityService.findBinding(identity)).thenReturn(null, (FederatedIdentityDO) null);
        doThrow(
                        new SsoAccountProvisioningService.ProvisionRaceException(
                                new RuntimeException("race")))
                .when(provisioningService)
                .provision(identity, conn);
        assertCode("36006", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "s1")));
    }

    @Test
    void unboundIdentityWithoutProvisioningIssuesBindingTicket() {
        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        stubCallback(conn, state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        ExternalIdentity identity = identity(PROVIDER_ID, "alice");
        when(adapter.verifyCallback(eq(conn), any(), anyMap())).thenReturn(identity);
        when(identityService.findBinding(identity)).thenReturn(null);

        String result = service.handleCallback(PROVIDER_ID, Map.of("state", "s1"));

        assertTrue(result.startsWith("/sso/complete?bind="));
        ArgumentCaptor<FederationTicket> ticket = ArgumentCaptor.forClass(FederationTicket.class);
        verify(stateStore).saveTicket(anyString(), ticket.capture(), eq(300));
        assertEquals(FederationTicket.Purpose.BINDING, ticket.getValue().getPurpose());
        assertNull(ticket.getValue().getUserId());
        verify(attributeSyncService, never()).syncFeishu(any(), any(), any());
    }

    @Test
    void directoryResolutionBindsUserAndHonoursLifecycleRestrictions() {
        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        stubCallback(conn, state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        ExternalIdentity identity = identity(PROVIDER_ID, "alice");
        when(adapter.verifyCallback(eq(conn), any(), anyMap())).thenReturn(identity);
        DirectoryLoginIdentityResolver resolver = mock(DirectoryLoginIdentityResolver.class);
        service.setDirectoryIdentities(resolver);
        when(resolver.inSourceTransaction(eq(conn), any()))
                .thenAnswer(
                        invocation ->
                                ((java.util.function.Supplier<?>) invocation.getArgument(1))
                                        .get());
        when(resolver.resolve(identity, conn)).thenReturn(USER);
        FederatedIdentityDO created = binding(USER);
        when(identityService.findBinding(identity)).thenReturn(null, created);
        when(userDao.lockById(USER)).thenReturn(activeUser());

        String result = service.handleCallback(PROVIDER_ID, Map.of("state", "s1"));

        assertTrue(result.startsWith("/sso/complete?ticket="));
        verify(identityService).createBinding(identity, USER);

        DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
        service.setDirectoryLifecycle(lifecycle);
        when(lifecycle.isSuspended(USER)).thenReturn(true);
        when(stateStore.consumeLoginState("s1"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        when(identityService.findBinding(identity)).thenReturn(created);
        assertCode("36007", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "s1")));

        when(lifecycle.isSuspended(USER)).thenReturn(false);
        when(lifecycle.revoked(eq(USER), any())).thenReturn(true);
        when(stateStore.consumeLoginState("s1"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 7L, 1L, null, null));
        assertCode("36007", () -> service.handleCallback(PROVIDER_ID, Map.of("state", "s1")));
    }

    @Test
    void completeLoginValidatesTicketsAndIssuesSsoSession() {
        assertCode("36005", () -> service.completeLogin("missing"));

        FederationTicket bindingTicket = ticket(FederationTicket.Purpose.BINDING, USER, null);
        when(stateStore.consumeTicket("binding")).thenReturn(bindingTicket);
        assertCode("36005", () -> service.completeLogin("binding"));

        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        FederationTicket loginTicket = ticket(FederationTicket.Purpose.LOGIN, USER, null);
        when(stateStore.consumeTicket("login")).thenReturn(loginTicket);
        when(registryService.requireEnabledConnectionState(PROVIDER_ID)).thenReturn(conn);
        when(userDao.lockById(USER)).thenReturn(activeUser());
        LoginResponse response = new LoginResponse(USER, "access", "refresh", null);
        when(sessionIssuanceService.issue(any(UserDO.class), eq(AuthMethod.SSO)))
                .thenReturn(response);

        assertSame(response, service.completeLogin("login"));
        verify(sessionIssuanceService).issue(any(UserDO.class), eq(AuthMethod.SSO));
        verify(sessionLinks).link(loginTicket, response);

        FederationTicket datedTicket = ticket(FederationTicket.Purpose.LOGIN, USER, 5000L);
        when(stateStore.consumeTicket("dated")).thenReturn(datedTicket);
        LoginResponse dated = new LoginResponse(USER, "access2", "refresh2", null);
        when(sessionIssuanceService.issue(
                        any(UserDO.class), eq(AuthMethod.SSO), eq(new Date(5000L))))
                .thenReturn(dated);
        assertSame(dated, service.completeLogin("dated"));

        FederationTicket stale = ticket(FederationTicket.Purpose.LOGIN, USER, null);
        stale.setAuthenticationVersion(2L);
        when(stateStore.consumeTicket("stale")).thenReturn(stale);
        assertCode("36005", () -> service.completeLogin("stale"));

        FederationTicket noUser = ticket(FederationTicket.Purpose.LOGIN, null, null);
        when(stateStore.consumeTicket("no-user")).thenReturn(noUser);
        assertCode("36007", () -> service.completeLogin("no-user"));

        FederationTicket disabledTicket = ticket(FederationTicket.Purpose.LOGIN, USER, null);
        when(stateStore.consumeTicket("disabled")).thenReturn(disabledTicket);
        when(userDao.lockById(USER)).thenReturn(disabledUser());
        assertCode("36007", () -> service.completeLogin("disabled"));
    }

    @Test
    void directoryAuthenticationAndCredentialTestDelegateToRegistry() {
        FederationConnectionDO conn = connection(PROVIDER_ID, "OIDC");
        when(registryService.requireEnabledConnection(PROVIDER_ID)).thenReturn(conn);
        when(registryService.requireEnabledConnectionState(PROVIDER_ID)).thenReturn(conn);
        DirectoryCredentialAuthenticator authenticator =
                mock(DirectoryCredentialAuthenticator.class);
        ExternalIdentity identity = identity(PROVIDER_ID, "alice");
        when(authenticator.authenticate(conn, "alice", "secret")).thenReturn(identity);
        FederatedIdentityDO binding = binding(USER);
        when(identityService.findBinding(identity)).thenReturn(binding);
        when(userDao.lockById(USER)).thenReturn(activeUser());

        String result =
                service.authenticateDirectory(
                        PROVIDER_ID, "alice", "secret", "/home", authenticator);

        assertTrue(result.startsWith("/sso/complete?ticket="));
        verify(authenticator).authenticate(conn, "alice", "secret");

        when(registryService.requireConnectionForTest(PROVIDER_ID)).thenReturn(conn);
        service.testDirectoryCredentials(PROVIDER_ID, "alice", "secret", authenticator, 99L);
        verify(registryService).markLoginTested(PROVIDER_ID, 1L, 99L);
    }

    @Test
    void beginNativeLoginRequiresNativeProtocolAndPersistsWorkbenchState() {
        when(registryService.requireEnabledConnection(PROVIDER_ID))
                .thenReturn(connection(PROVIDER_ID, "OIDC"));
        assertCode("36002", () -> service.beginNativeLogin(PROVIDER_ID, "/next"));

        FederationConnectionDO nativeConnection = connection(PROVIDER_ID, "DINGTALK");
        nativeConnection.setClientId("client-1");
        nativeConnection.setIssuer("https://oapi.dingtalk.com");
        nativeConnection.setScopes(null);
        when(registryService.requireEnabledConnection(PROVIDER_ID))
                .thenReturn(nativeConnection);

        Map<String, String> result = service.beginNativeLogin(PROVIDER_ID, "/next");

        assertEquals("client-1", result.get("clientId"));
        assertEquals("https://oapi.dingtalk.com", result.get("tenantId"));
        assertEquals("DINGTALK", result.get("protocol"));
        assertEquals("", result.get("scopes"));
        assertEquals(
                BASE_URL + "/api/auth/sso/7/callback", result.get("callbackUrl"));
        ArgumentCaptor<FederationLoginState> state =
                ArgumentCaptor.forClass(FederationLoginState.class);
        verify(stateStore).saveLoginState(anyString(), state.capture(), eq(600));
        assertEquals("workbench", state.getValue().getNativeEntry());
        assertEquals("/next", state.getValue().getReturnPath());
        assertEquals(FederationLoginState.Purpose.LOGIN, state.getValue().getPurpose());
    }

    @Test
    void authenticationVersionComparisonRejectsMissingOrStaleConnections() {
        assertCode("36005", () -> FederationLoginService.requireAuthenticationVersion(1L, null));

        FederationConnectionDO current = connection(PROVIDER_ID, "OIDC");
        current.setAuthenticationVersion(null);
        assertDoesNotThrow(
                () -> FederationLoginService.requireAuthenticationVersion(null, current));
        assertCode(
                "36005",
                () -> FederationLoginService.requireAuthenticationVersion(1L, current));
        current.setAuthenticationVersion(2L);
        assertDoesNotThrow(
                () -> FederationLoginService.requireAuthenticationVersion(2L, current));
        assertCode(
                "36005",
                () -> FederationLoginService.requireAuthenticationVersion(null, current));
    }

    private void stubCallback(FederationConnectionDO conn, FederationLoginState state) {
        when(registryService.requireEnabledConnection(PROVIDER_ID)).thenReturn(conn);
        when(registryService.requireEnabledConnectionState(PROVIDER_ID)).thenReturn(conn);
        when(stateStore.consumeLoginState("s1")).thenReturn(state);
    }

    private static FederationConnectionDO connection(Long id, String protocol) {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(id);
        connection.setProtocol(protocol);
        connection.setName("Provider");
        connection.setIssuer("https://idp.test");
        connection.setAuthenticationVersion(1L);
        connection.setAutoProvision(0);
        connection.setBindExistingByUsername(0);
        connection.setProtocolConfig("{}");
        return connection;
    }

    private static FederationLoginState state(
            FederationLoginState.Purpose purpose,
            Long providerId,
            Long configurationVersion,
            Long bindUserId,
            String returnPath) {
        FederationLoginState state = new FederationLoginState();
        state.setPurpose(purpose);
        state.setProviderId(providerId);
        state.setConfigurationVersion(configurationVersion);
        state.setBindUserId(bindUserId);
        state.setReturnPath(returnPath);
        state.setRedirectUri(BASE_URL + "/api/auth/sso/7/callback");
        state.setRequestId("request-1");
        state.setNonce("nonce-1");
        state.setCodeVerifier("verifier-1");
        state.setAuthenticatedAtMillis(1000L);
        return state;
    }

    private static ExternalIdentity identity(Long providerId, String subject) {
        return new ExternalIdentity(
                providerId, "https://idp.test", subject, "Alice", "alice@example.com");
    }

    private static FederatedIdentityDO binding(Long userId) {
        FederatedIdentityDO binding = new FederatedIdentityDO();
        binding.setId(1L);
        binding.setProviderId(PROVIDER_ID);
        binding.setUserId(userId);
        binding.setSubject("alice");
        return binding;
    }

    private static FederationTicket ticket(
            FederationTicket.Purpose purpose, Long userId, Long authenticatedAtMillis) {
        FederationTicket ticket = new FederationTicket();
        ticket.setPurpose(purpose);
        ticket.setProviderId(PROVIDER_ID);
        ticket.setAuthenticationVersion(1L);
        ticket.setUserId(userId);
        ticket.setAuthenticatedAtMillis(authenticatedAtMillis);
        ticket.setIssuer("https://idp.test");
        ticket.setSubject("alice");
        ticket.setProviderName("Provider");
        return ticket;
    }

    private static UserDO activeUser() {
        UserDO user = new UserDO();
        user.setId(USER);
        user.setStatus(0);
        return user;
    }

    private static UserDO disabledUser() {
        UserDO user = new UserDO();
        user.setId(USER);
        user.setStatus(1);
        return user;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Map<String, String>> mapCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(Map.class);
    }

    private static void assertCode(String code, Runnable action) {
        assertEquals(code, assertThrows(BizException.class, action::run).getCode());
    }
}
