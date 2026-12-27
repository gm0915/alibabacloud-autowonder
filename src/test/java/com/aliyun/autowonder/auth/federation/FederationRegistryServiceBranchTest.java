package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectorySourceDao;
import com.aliyun.autowonder.auth.directory.DirectorySourceDO;
import com.aliyun.autowonder.auth.federation.dto.CreateConnectionRequest;
import com.aliyun.autowonder.auth.federation.dto.CreateIdpRequest;
import com.aliyun.autowonder.auth.federation.dto.FederationConnectionVO;
import com.aliyun.autowonder.auth.federation.dto.FederationOverviewVO;
import com.aliyun.autowonder.auth.federation.dto.SsoProviderVO;
import com.aliyun.autowonder.auth.federation.dto.UpdateConnectionRequest;
import com.aliyun.autowonder.auth.federation.dto.UpdateIdpRequest;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.security.crypto.SecretCrypto;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

class FederationRegistryServiceBranchTest {
    private static final Long IDP_ID = 3L;
    private static final Long PROVIDER_ID = 7L;

    private FederationIdpDao idpDao;
    private FederationConnectionDao connectionDao;
    private FederatedIdentityDao identityDao;
    private DirectorySourceDao directorySourceDao;
    private SecretCrypto secretCrypto;
    private FederationProtocolAdapter oidcAdapter;
    private PlatformAuthConfigService authConfigService;
    private FederationRegistryService service;

    @BeforeEach
    void setUp() {
        idpDao = mock(FederationIdpDao.class);
        connectionDao = mock(FederationConnectionDao.class);
        identityDao = mock(FederatedIdentityDao.class);
        directorySourceDao = mock(DirectorySourceDao.class);
        secretCrypto = mock(SecretCrypto.class);
        oidcAdapter = mock(FederationProtocolAdapter.class);
        when(oidcAdapter.protocol()).thenReturn(FederationProtocol.OIDC);
        when(secretCrypto.decrypt(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(secretCrypto.encrypt(any()))
                .thenAnswer(
                        invocation -> {
                            String plain = invocation.getArgument(0);
                            return plain == null ? null : "kc:" + plain;
                        });
        when(secretCrypto.mask(anyString())).thenReturn("**masked**");
        authConfigService = mock(PlatformAuthConfigService.class);
        service =
                new FederationRegistryService(
                        idpDao,
                        connectionDao,
                        identityDao,
                        directorySourceDao,
                        secretCrypto,
                        List.of(oidcAdapter),
                        authConfigService);
        AutoWonderContext.get().setUserId(100L);
    }

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void adapterLookupRejectsNullAndUnknownProtocolsAndReturnsRegisteredAdapter() {
        assertCode("36002", () -> service.adapterFor(null));
        assertCode("36002", () -> service.adapterFor(FederationProtocol.CAS));
        assertSame(oidcAdapter, service.adapterFor(FederationProtocol.OIDC));
    }

    @Test
    void loginProvidersAndOverviewSkipDisabledOrMissingIdps() {
        FederationIdpDO enabledIdp = idp(IDP_ID, "Enabled", 1);
        FederationIdpDO disabledIdp = idp(4L, "Disabled", 0);
        FederationConnectionDO first = connection(PROVIDER_ID, IDP_ID, "First", "OIDC");
        first.setClientSecret("secret");
        FederationConnectionDO disabledIdpConnection = connection(8L, 4L, "Second", "OIDC");
        disabledIdpConnection.setClientSecret("  ");
        FederationConnectionDO orphan = connection(9L, 99L, "Orphan", "OIDC");
        orphan.setClientSecret(null);

        when(idpDao.listAll()).thenReturn(List.of(enabledIdp, disabledIdp));
        when(connectionDao.listByEnabled(1))
                .thenReturn(List.of(first, disabledIdpConnection, orphan));

        List<SsoProviderVO> providers = service.listLoginProviders();
        assertEquals(1, providers.size());
        assertEquals(PROVIDER_ID, providers.get(0).getProviderId());
        assertEquals("Enabled", providers.get(0).getIdpName());

        when(connectionDao.listAll())
                .thenReturn(List.of(first, disabledIdpConnection, orphan));
        when(authConfigService.defaultProviderId()).thenReturn(PROVIDER_ID);
        List<FederationConnectionVO> connections = service.listConnections();
        assertEquals(3, connections.size());
        assertTrue(connections.get(0).getClientSecretConfigured());
        assertEquals("**masked**", connections.get(0).getClientSecretMasked());
        assertTrue(connections.get(0).getDefaultLogin());
        assertFalse(connections.get(1).getClientSecretConfigured());
        assertNull(connections.get(1).getClientSecretMasked());
        assertNull(connections.get(2).getIdpName());
        assertFalse(connections.get(2).getDefaultLogin());

        FederationOverviewVO overview = service.overview();
        assertEquals(2, overview.getIdps().size());
        assertEquals(3, overview.getConnections().size());
        assertEquals("Enabled", overview.getConnections().get(0).getIdpName());
        assertTrue(overview.getConnections().get(0).getClientSecretConfigured());
        assertFalse(overview.getConnections().get(1).getClientSecretConfigured());
        assertNull(overview.getConnections().get(2).getIdpName());
    }

    @Test
    void createConnectionValidatesRequestIdpProtocolNameAndEnableFlag() {
        assertCode("10001", () -> service.createConnection(null));
        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));

        CreateConnectionRequest missingIdp = oidcRequest("n");
        missingIdp.setIdpId(null);
        assertCode("10001", () -> service.createConnection(missingIdp));

        CreateConnectionRequest unknownIdp = oidcRequest("n");
        unknownIdp.setIdpId(99L);
        assertCode("36009", () -> service.createConnection(unknownIdp));

        CreateConnectionRequest badProtocol = oidcRequest("n");
        badProtocol.setProtocol("NOPE");
        assertCode("10001", () -> service.createConnection(badProtocol));

        CreateConnectionRequest blankName = oidcRequest("  ");
        assertParamKey("federation.name_required", () -> service.createConnection(blankName));

        CreateConnectionRequest longName = oidcRequest("n".repeat(65));
        assertParamKey("federation.name_too_long", () -> service.createConnection(longName));

        when(connectionDao.findByName("Existing")).thenReturn(connection(55L, IDP_ID, "Existing", "OIDC"));
        assertCode("36011", () -> service.createConnection(oidcRequest("Existing")));

        CreateConnectionRequest enabled = oidcRequest("enabled");
        enabled.setEnabled(1);
        BizException testRequired =
                assertThrows(BizException.class, () -> service.createConnection(enabled));
        assertEquals("federation.login_test_required", testRequired.getMessageKey());

        CreateConnectionRequest noSecret = oidcRequest("no-secret");
        noSecret.setClientSecret("  ");
        assertParamKey("federation.client_secret_required", () -> service.createConnection(noSecret));

        CreateConnectionRequest longClaim = oidcRequest("long-claim");
        longClaim.setUsernameClaim("c".repeat(129));
        assertParamKey("federation.claim_name_too_long", () -> service.createConnection(longClaim));

        CreateConnectionRequest longFeishu = oidcRequest("long-feishu");
        longFeishu.setFeishuUserIdClaim("c".repeat(129));
        assertParamKey("federation.claim_name_too_long", () -> service.createConnection(longFeishu));

        CreateConnectionRequest noIssuer = oidcRequest("no-issuer");
        noIssuer.setIssuer(" ");
        assertParamKey("federation.issuer_required", () -> service.createConnection(noIssuer));

        CreateConnectionRequest samlMissing = samlRequest("saml-missing");
        samlMissing.setSamlCert(null);
        assertParamKey("federation.saml_config_required", () -> service.createConnection(samlMissing));

        CreateConnectionRequest oidcMissing = oidcRequest("oidc-missing");
        oidcMissing.setOidcJwksUrl(" ");
        assertParamKey("federation.oidc_config_required", () -> service.createConnection(oidcMissing));

        CreateConnectionRequest bindWithoutClaim = casRequest("cas-bind");
        bindWithoutClaim.setBindExistingByUsername(1);
        bindWithoutClaim.setUsernameClaim(null);
        bindWithoutClaim.setSubjectClaim(null);
        assertParamKey(
                "federation.bind_existing_requires_username_claim",
                () -> service.createConnection(bindWithoutClaim));

        CreateConnectionRequest defaultDisabled = oidcRequest("default-disabled");
        defaultDisabled.setDefaultLogin(true);
        assertParamKey(
                "federation.default_login_requires_enabled",
                () -> service.createConnection(defaultDisabled));
    }

    @Test
    void createConnectionPersistsNormalizedDefaultsAndUsernameClaim() {
        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));
        AtomicReference<FederationConnectionDO> inserted = new AtomicReference<>();
        doAnswer(
                        invocation -> {
                            FederationConnectionDO row = invocation.getArgument(0);
                            row.setId(PROVIDER_ID);
                            inserted.set(row);
                            return 1;
                        })
                .when(connectionDao)
                .insert(any());
        when(connectionDao.findById(PROVIDER_ID)).thenAnswer(i -> inserted.get());
        when(authConfigService.defaultProviderId()).thenReturn(null);
        CreateConnectionRequest request = oidcRequest("Created");
        request.setSubjectClaim("tid:oid");
        request.setAutoProvision(2);
        request.setBindExistingByUsername(1);
        request.setSortOrder(null);
        request.setScopes("  openid  ");

        FederationConnectionVO vo = service.createConnection(request);

        assertEquals("sub", inserted.get().getUsernameClaim());
        assertEquals("sub", vo.getUsernameClaim());
        assertEquals("kc:plain-secret", inserted.get().getClientSecret());
        assertEquals(0, inserted.get().getAutoProvision());
        assertEquals(1, inserted.get().getBindExistingByUsername());
        assertEquals(0, inserted.get().getSortOrder());
        assertEquals("openid", inserted.get().getScopes());
        assertEquals("true", vo.getProtocolConfig().get("strictIssuer"));
        verify(connectionDao)
                .recordAudit(PROVIDER_ID, 100L, "CONNECTION_CREATED", 1L);

        CreateConnectionRequest explicitClaim = oidcRequest("Explicit");
        explicitClaim.setUsernameClaim(" preferred_username ");
        AtomicReference<FederationConnectionDO> second = new AtomicReference<>();
        doAnswer(
                        invocation -> {
                            FederationConnectionDO row = invocation.getArgument(0);
                            row.setId(8L);
                            second.set(row);
                            return 1;
                        })
                .when(connectionDao)
                .insert(any());
        when(connectionDao.findById(8L)).thenAnswer(i -> second.get());
        service.createConnection(explicitClaim);
        assertEquals("preferred_username", second.get().getUsernameClaim());
    }

    @Test
    void reserveConnectionValidatesAndCreatesDisabledDraft() {
        assertCode("10001", () -> service.reserveConnection(null));
        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));
        AtomicReference<FederationConnectionDO> inserted = new AtomicReference<>();
        doAnswer(
                        invocation -> {
                            FederationConnectionDO row = invocation.getArgument(0);
                            row.setId(PROVIDER_ID);
                            inserted.set(row);
                            return 1;
                        })
                .when(connectionDao)
                .insert(any());
        when(connectionDao.findById(PROVIDER_ID)).thenAnswer(i -> inserted.get());
        when(authConfigService.defaultProviderId()).thenReturn(null);
        CreateConnectionRequest request = new CreateConnectionRequest();
        request.setIdpId(IDP_ID);
        request.setName("Draft");
        request.setProtocol("OIDC");

        FederationConnectionVO vo = service.reserveConnection(request);

        assertEquals(0, inserted.get().getEnabled());
        assertEquals(1, inserted.get().getVerificationRequired());
        assertEquals("", inserted.get().getIssuer());
        assertTrue(inserted.get().getProtocolConfig().contains("strictIssuer"));
        assertEquals(PROVIDER_ID, vo.getId());
    }

    @Test
    void updateConnectionValidatesSecretClearDefaultAndVersion() {
        FederationConnectionDO stored = storedOidc();
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(stored);
        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));
        when(authConfigService.defaultProviderId()).thenReturn(null);
        when(authConfigService.allowPasswordLogin()).thenReturn(true);

        FederationConnectionVO unchanged =
                service.updateConnection(PROVIDER_ID, null);
        assertEquals(PROVIDER_ID, unchanged.getId());
        verify(connectionDao, never()).update(any());

        UpdateConnectionRequest conflictingClear = new UpdateConnectionRequest();
        conflictingClear.setClearClientSecret(true);
        conflictingClear.setClientSecret("new-secret");
        assertCode("10001", () -> service.updateConnection(PROVIDER_ID, conflictingClear));

        stored.setVerificationRequired(1);
        stored.setTestedVersion(0L);
        UpdateConnectionRequest enable = new UpdateConnectionRequest();
        enable.setEnabled(1);
        BizException testRequired =
                assertThrows(BizException.class, () -> service.updateConnection(PROVIDER_ID, enable));
        assertEquals("federation.login_test_required", testRequired.getMessageKey());

        stored.setVerificationRequired(0);
        stored.setTestedVersion(1L);
        stored.setAuthenticationVersion(1L);
        stored.setClientSecret(null);
        assertParamKey(
                "federation.client_secret_required",
                () -> service.updateConnection(PROVIDER_ID, enable));

        stored.setClientSecret("kc:old");
        stored.setEnabled(0);
        UpdateConnectionRequest defaultDisabled = new UpdateConnectionRequest();
        defaultDisabled.setDefaultLogin(true);
        assertParamKey(
                "federation.default_login_requires_enabled",
                () -> service.updateConnection(PROVIDER_ID, defaultDisabled));
    }

    @Test
    void updateConnectionMergesProtocolConfigAndIncrementsAuthenticationVersion() {
        FederationConnectionDO stored = storedOidc();
        stored.setUsernameClaim("sub");
        stored.setProtocolConfig("{\"strictIssuer\":\"true\"}");
        stored.setAutoProvision(0);
        stored.setBindExistingByUsername(0);
        stored.setEnabled(1);
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(stored);
        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));
        when(authConfigService.defaultProviderId()).thenReturn(null);
        when(authConfigService.allowPasswordLogin()).thenReturn(true);
        UpdateConnectionRequest request = new UpdateConnectionRequest();
        request.setProtocolConfig(Map.of("agentId", "agent-1"));
        request.setAutoProvision(1);
        request.setBindExistingByUsername(1);
        request.setSortOrder(5);
        request.setClientSecret("new-secret");
        request.setDefaultLogin(false);

        service.updateConnection(PROVIDER_ID, request);

        assertEquals(2L, stored.getAuthenticationVersion());
        assertEquals(1, stored.getVerificationRequired());
        assertNull(stored.getTestedVersion());
        assertEquals(0, stored.getEnabled());
        assertEquals(1, stored.getAutoProvision());
        assertEquals(1, stored.getBindExistingByUsername());
        assertEquals(5, stored.getSortOrder());
        assertEquals("kc:new-secret", stored.getClientSecret());
        assertTrue(stored.getProtocolConfig().contains("agent-1"));
        assertTrue(stored.getProtocolConfig().contains("strictIssuer"));
        verify(connectionDao).update(stored);
        verify(authConfigService).disableAutoRedirectIfDefault(PROVIDER_ID);
        verify(authConfigService).clearDefaultProviderIfMatches(PROVIDER_ID);
    }

    @Test
    void updateConnectionVersionedWriteAndDefaultPromotionArePersisted() {
        FederationConnectionDO stored = storedOidc();
        stored.setVerificationRequired(0);
        stored.setTestedVersion(1L);
        stored.setAuthenticationVersion(1L);
        stored.setEnabled(0);
        stored.setVersion(4L);
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(stored);
        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));
        when(authConfigService.defaultProviderId()).thenReturn(null);
        when(authConfigService.allowPasswordLogin()).thenReturn(true);
        when(connectionDao.updateVersioned(any())).thenReturn(1);
        UpdateConnectionRequest request = new UpdateConnectionRequest();
        request.setExpectedVersion(4L);
        request.setEnabled(1);
        request.setDefaultLogin(true);

        service.updateConnection(PROVIDER_ID, request);

        assertEquals(1, stored.getEnabled());
        assertEquals(4L, stored.getVersion());
        verify(connectionDao).updateVersioned(stored);
        verify(authConfigService).setDefaultProvider(PROVIDER_ID);

        UpdateConnectionRequest disabledDefault = new UpdateConnectionRequest();
        disabledDefault.setExpectedVersion(4L);
        stored.setEnabled(0);
        when(authConfigService.defaultProviderId()).thenReturn(PROVIDER_ID);
        service.updateConnection(PROVIDER_ID, disabledDefault);
        verify(connectionDao, times(2)).updateVersioned(stored);
    }

    @Test
    void requireConnectionForTestValidatesConfigAndDecryptsSecret() {
        assertCode("36001", () -> service.requireConnectionForTest(PROVIDER_ID));
        FederationConnectionDO stored = storedOidc();
        stored.setOidcJwksUrl(null);
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(stored);
        assertParamKey(
                "federation.oidc_config_required",
                () -> service.requireConnectionForTest(PROVIDER_ID));

        stored.setOidcJwksUrl("https://issuer.example.com/keys");
        stored.setClientSecret("cipher");
        FederationConnectionDO result = service.requireConnectionForTest(PROVIDER_ID);
        assertSame(stored, result);
    }

    @Test
    void markLoginTestedRejectsMissingVersionOrConcurrentChange() {
        assertCode("10409", () -> service.markLoginTested(PROVIDER_ID, null));
        when(connectionDao.markLoginTested(PROVIDER_ID, 2L)).thenReturn(0);
        assertCode("10409", () -> service.markLoginTested(PROVIDER_ID, 2L, 99L));

        when(connectionDao.markLoginTested(PROVIDER_ID, 2L)).thenReturn(1);
        service.markLoginTested(PROVIDER_ID, 2L, 99L);
        verify(connectionDao).recordAudit(PROVIDER_ID, 99L, "LOGIN_TEST_SUCCEEDED", 2L);
    }

    @Test
    void deleteConnectionChecksBindingsDirectoryLinksAndLoginPath() {
        assertCode("36001", () -> service.deleteConnection(PROVIDER_ID));
        FederationConnectionDO stored = storedOidc();
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(stored);

        when(identityDao.countByProvider(PROVIDER_ID)).thenReturn(1L);
        assertCode("36013", () -> service.deleteConnection(PROVIDER_ID));

        when(identityDao.countByProvider(PROVIDER_ID)).thenReturn(0L);
        when(directorySourceDao.findByConnectionId(PROVIDER_ID))
                .thenReturn(new DirectorySourceDO());
        assertCode("36028", () -> service.deleteConnection(PROVIDER_ID));

        when(directorySourceDao.findByConnectionId(PROVIDER_ID)).thenReturn(null);
        when(authConfigService.allowPasswordLogin()).thenReturn(true);
        service.deleteConnection(PROVIDER_ID);
        verify(connectionDao).deleteById(PROVIDER_ID);
        verify(authConfigService).clearDefaultProviderIfMatches(PROVIDER_ID);
    }

    @Test
    void snapshotConnectionReturnsNullForMissingRows() {
        assertNull(service.snapshotConnection(null));
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(null);
        assertNull(service.snapshotConnection(PROVIDER_ID));

        FederationConnectionDO stored = storedOidc();
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(stored);
        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));
        when(authConfigService.defaultProviderId()).thenReturn(PROVIDER_ID);
        FederationConnectionVO snapshot = service.snapshotConnection(PROVIDER_ID);
        assertEquals(PROVIDER_ID, snapshot.getId());
        assertTrue(snapshot.getDefaultLogin());
    }

    @Test
    void updateIdpHandlesMissingNameDisableAndAutoRedirectCleanup() {
        when(idpDao.findById(IDP_ID)).thenReturn(null);
        assertCode("36009", () -> service.updateIdp(IDP_ID, new UpdateIdpRequest()));

        FederationIdpDO idp = idp(IDP_ID, "Idp", 1);
        when(idpDao.findById(IDP_ID)).thenReturn(idp);
        when(idpDao.listAll()).thenReturn(List.of(idp));
        FederationConnectionDO connection = storedOidc();
        when(connectionDao.listAll()).thenReturn(List.of(connection));
        when(connectionDao.listByEnabled(1)).thenReturn(List.of(connection));
        when(authConfigService.allowPasswordLogin()).thenReturn(true);
        UpdateIdpRequest rename = new UpdateIdpRequest();
        rename.setName("Renamed");
        rename.setDescription("desc");
        service.updateIdp(IDP_ID, rename);
        assertEquals("Renamed", idp.getName());
        assertEquals("desc", idp.getDescription());
        verify(idpDao).update(idp);

        UpdateIdpRequest disable = new UpdateIdpRequest();
        disable.setEnabled(0);
        service.updateIdp(IDP_ID, disable);
        assertEquals(0, idp.getEnabled());
        verify(authConfigService).disableAutoRedirectIfDefault(PROVIDER_ID);

        UpdateIdpRequest enable = new UpdateIdpRequest();
        enable.setEnabled(1);
        service.updateIdp(IDP_ID, enable);
        assertEquals(1, idp.getEnabled());

        when(idpDao.findById(IDP_ID)).thenReturn(idp);
        service.updateIdp(IDP_ID, null);
        verify(idpDao, times(4)).update(idp);
    }

    @Test
    void createAndDeleteIdpValidateNamesAndUsage() {
        CreateIdpRequest blank = new CreateIdpRequest();
        blank.setName(" ");
        assertParamKey("federation.idp_name_required", () -> service.createIdp(blank, 5L));
        assertParamKey("federation.idp_name_required", () -> service.createIdp(null, 5L));

        when(idpDao.findById(IDP_ID)).thenReturn(null);
        assertCode("36009", () -> service.deleteIdp(IDP_ID));

        when(idpDao.findById(IDP_ID)).thenReturn(idp(IDP_ID, "Idp", 1));
        when(connectionDao.countByIdp(IDP_ID)).thenReturn(1L);
        assertCode("36010", () -> service.deleteIdp(IDP_ID));

        when(connectionDao.countByIdp(IDP_ID)).thenReturn(0L);
        service.deleteIdp(IDP_ID);
        verify(idpDao).deleteById(IDP_ID);
    }

    private FederationConnectionDO storedOidc() {
        FederationConnectionDO connection = connection(PROVIDER_ID, IDP_ID, "Existing", "OIDC");
        connection.setAuthenticationVersion(1L);
        connection.setTestedVersion(1L);
        connection.setVerificationRequired(0);
        connection.setProtocolConfig("{\"strictIssuer\":\"true\"}");
        connection.setClientSecret("cipher");
        connection.setVersion(1L);
        return connection;
    }

    private static CreateConnectionRequest oidcRequest(String name) {
        CreateConnectionRequest request = new CreateConnectionRequest();
        request.setIdpId(IDP_ID);
        request.setName(name);
        request.setProtocol("OIDC");
        request.setIssuer("https://issuer.example.com");
        request.setOidcAuthorizeUrl("https://issuer.example.com/authorize");
        request.setOidcTokenUrl("https://issuer.example.com/token");
        request.setOidcJwksUrl("https://issuer.example.com/keys");
        request.setClientId("client-1");
        request.setClientSecret("plain-secret");
        return request;
    }

    private static CreateConnectionRequest samlRequest(String name) {
        CreateConnectionRequest request = new CreateConnectionRequest();
        request.setIdpId(IDP_ID);
        request.setName(name);
        request.setProtocol("SAML2");
        request.setIssuer("https://issuer.example.com");
        request.setSamlSsoUrl("https://issuer.example.com/sso");
        request.setSamlCert("cert-1");
        return request;
    }

    private static CreateConnectionRequest casRequest(String name) {
        CreateConnectionRequest request = new CreateConnectionRequest();
        request.setIdpId(IDP_ID);
        request.setName(name);
        request.setProtocol("CAS");
        request.setIssuer("https://issuer.example.com");
        request.setOidcAuthorizeUrl("https://issuer.example.com/authorize");
        request.setOidcTokenUrl("https://issuer.example.com/validate");
        return request;
    }

    private static FederationIdpDO idp(Long id, String name, int enabled) {
        FederationIdpDO idp = new FederationIdpDO();
        idp.setId(id);
        idp.setName(name);
        idp.setEnabled(enabled);
        return idp;
    }

    private static FederationConnectionDO connection(
            Long id, Long idpId, String name, String protocol) {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(id);
        connection.setIdpId(idpId);
        connection.setName(name);
        connection.setProtocol(protocol);
        connection.setEnabled(1);
        connection.setIssuer("https://issuer.example.com");
        connection.setOidcAuthorizeUrl("https://issuer.example.com/authorize");
        connection.setOidcTokenUrl("https://issuer.example.com/token");
        connection.setOidcJwksUrl("https://issuer.example.com/keys");
        connection.setClientId("client-1");
        connection.setSamlSsoUrl("https://issuer.example.com/sso");
        connection.setSamlCert("cert-1");
        connection.setSortOrder(0);
        return connection;
    }

    private static void assertCode(String code, Runnable action) {
        assertEquals(code, assertThrows(BizException.class, action::run).getCode());
    }

    private static void assertParamKey(String key, Runnable action) {
        assertEquals(key, assertThrows(BizException.class, action::run).getMessageKey());
    }
}
