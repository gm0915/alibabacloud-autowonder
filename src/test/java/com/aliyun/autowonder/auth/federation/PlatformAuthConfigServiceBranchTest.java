package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.auth.federation.dto.SsoLoginConfigVO;
import com.aliyun.autowonder.auth.federation.dto.UpdatePlatformAuthConfigRequest;
import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

class PlatformAuthConfigServiceBranchTest {
    private static final Long PROVIDER_ID = 7L;
    private static final Long IDP_ID = 3L;

    private PlatformAuthConfigDao configDao;
    private FederationConnectionDao connectionDao;
    private FederationIdpDao idpDao;
    private PlatformAuthConfigService service;

    @BeforeEach
    void setUp() {
        configDao = mock(PlatformAuthConfigDao.class);
        connectionDao = mock(FederationConnectionDao.class);
        idpDao = mock(FederationIdpDao.class);
        service = new PlatformAuthConfigService(configDao, connectionDao, idpDao);
    }

    @Test
    void readersHandleNullColumnsAndMissingRowDefaults() {
        PlatformAuthConfigDO stored = config(null, null);
        stored.setAllowPasswordLogin(null);
        stored.setAutoRedirectEnabled(null);
        stored.setVersion(null);
        when(configDao.find()).thenReturn(stored);

        assertTrue(service.registrationEnabled());
        assertTrue(service.allowPasswordLogin());
        assertFalse(service.autoRedirectEnabled());
        assertFalse(service.isDefaultProvider(null));
        assertFalse(service.isDefaultProvider(123L));

        PlatformAuthConfigVO current = service.current();
        assertEquals(0L, current.getVersion());
        assertEquals(Boolean.TRUE, current.getRegistrationEnabled());
        assertEquals(Boolean.TRUE, current.getAllowPasswordLogin());
        assertEquals(Boolean.FALSE, current.getAutoRedirectEnabled());

        SsoLoginConfigVO publicConfig = service.publicConfig();
        assertEquals(Boolean.TRUE, publicConfig.getRegistrationEnabled());
        assertEquals(Boolean.TRUE, publicConfig.getAllowPasswordLogin());
        assertEquals(Boolean.FALSE, publicConfig.getAutoRedirectEnabled());
        assertNull(publicConfig.getDefaultProviderId());

        when(configDao.find()).thenReturn(null);
        PlatformAuthConfigVO missing = service.current();
        assertEquals(0L, missing.getVersion());
        assertEquals(Boolean.TRUE, missing.getRegistrationEnabled());
        assertEquals(Boolean.TRUE, missing.getAllowPasswordLogin());
        assertEquals(Boolean.FALSE, missing.getAutoRedirectEnabled());
        assertNull(missing.getDefaultProviderId());

        PlatformAuthConfigDO defaults = config(0, PROVIDER_ID);
        defaults.setAllowPasswordLogin(0);
        defaults.setAutoRedirectEnabled(1);
        defaults.setVersion(3L);
        when(configDao.find()).thenReturn(defaults);
        assertFalse(service.registrationEnabled());
        assertFalse(service.allowPasswordLogin());
        assertTrue(service.autoRedirectEnabled());
        assertTrue(service.isDefaultProvider(PROVIDER_ID));
        assertEquals(3L, service.current().getVersion());
    }

    @Test
    void updateRejectsStaleVersionAndAcceptsMatchingOrNullVersion() {
        PlatformAuthConfigDO stored = config(1, null);
        stored.setVersion(null);
        when(configDao.lock()).thenReturn(stored);
        when(configDao.find()).thenReturn(stored);
        UpdatePlatformAuthConfigRequest stale = new UpdatePlatformAuthConfigRequest();
        stale.setExpectedVersion(5L);
        BizException conflict = assertThrows(BizException.class, () -> service.update(stale));
        assertEquals("10409", conflict.getCode());

        UpdatePlatformAuthConfigRequest matching = new UpdatePlatformAuthConfigRequest();
        matching.setExpectedVersion(0L);
        matching.setRegistrationEnabled(true);
        service.update(matching);
        assertEquals(1, stored.getRegistrationEnabled());
        verify(configDao).update(stored);
    }

    @Test
    void updateWithNullRequestOnlyPersistsTheLockedRow() {
        PlatformAuthConfigDO stored = config(1, null);
        when(configDao.lock()).thenReturn(stored);
        when(configDao.find()).thenReturn(stored);

        PlatformAuthConfigVO result = service.update(null);

        assertEquals(Boolean.TRUE, result.getRegistrationEnabled());
        verify(connectionDao, never()).findById(any());
        verify(configDao).update(stored);
    }

    @Test
    void updatePersistsDefaultProviderAndValidatesRedirectInvariants() {
        PlatformAuthConfigDO stored = config(1, null);
        when(configDao.lock()).thenReturn(stored);
        when(configDao.find()).thenReturn(stored);
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(connection(1));
        when(idpDao.findById(IDP_ID)).thenReturn(idp(1));

        UpdatePlatformAuthConfigRequest setDefault = new UpdatePlatformAuthConfigRequest();
        setDefault.setDefaultProviderId(PROVIDER_ID);
        service.update(setDefault);
        assertEquals(PROVIDER_ID, stored.getDefaultProviderId());

        PlatformAuthConfigDO redirectWithoutDefault = config(1, null);
        redirectWithoutDefault.setAutoRedirectEnabled(1);
        when(configDao.lock()).thenReturn(redirectWithoutDefault);
        UpdatePlatformAuthConfigRequest enableRedirect = new UpdatePlatformAuthConfigRequest();
        enableRedirect.setAutoRedirectEnabled(true);
        BizException missingDefault =
                assertThrows(BizException.class, () -> service.update(enableRedirect));
        assertEquals("36021", missingDefault.getCode());

        PlatformAuthConfigDO clearingWithRedirect = config(1, PROVIDER_ID);
        clearingWithRedirect.setAutoRedirectEnabled(1);
        when(configDao.lock()).thenReturn(clearingWithRedirect);
        UpdatePlatformAuthConfigRequest clearDefault = new UpdatePlatformAuthConfigRequest();
        clearDefault.setClearDefaultProvider(true);
        assertThrows(BizException.class, () -> service.update(clearDefault));
    }

    @Test
    void disablingPasswordLoginRespectsNullColumnAndExistingClosure() {
        PlatformAuthConfigDO stored = config(1, null);
        stored.setAllowPasswordLogin(null);
        stored.setPasswordResetGeneration(null);
        when(configDao.lock()).thenReturn(stored);
        when(configDao.find()).thenReturn(stored);
        when(connectionDao.listByEnabled(1)).thenReturn(List.of(connection(1)));
        when(idpDao.listAll()).thenReturn(List.of(idp(1)));
        UpdatePlatformAuthConfigRequest request = new UpdatePlatformAuthConfigRequest();
        request.setAllowPasswordLogin(false);

        service.update(request);

        assertEquals(0, stored.getAllowPasswordLogin());
        assertEquals(1L, stored.getPasswordResetGeneration());
    }

    @Test
    void lockPasswordResetGenerationRejectsClosedPasswordLogin() {
        PlatformAuthConfigDO open = config(1, null);
        open.setAllowPasswordLogin(null);
        open.setPasswordResetGeneration(null);
        when(configDao.lock()).thenReturn(open);
        assertEquals(0L, service.lockPasswordResetGeneration());

        PlatformAuthConfigDO closed = config(1, null);
        closed.setAllowPasswordLogin(0);
        when(configDao.lock()).thenReturn(closed);
        BizException error =
                assertThrows(BizException.class, () -> service.lockPasswordResetGeneration());
        assertEquals("36019", error.getCode());
    }

    @Test
    void clearDefaultProviderIfMatchesIgnoresNullAndMismatch() {
        service.clearDefaultProviderIfMatches(null);
        verify(configDao, never()).lock();

        PlatformAuthConfigDO stored = config(1, PROVIDER_ID);
        stored.setAutoRedirectEnabled(1);
        when(configDao.lock()).thenReturn(stored);

        service.clearDefaultProviderIfMatches(99L);
        assertEquals(PROVIDER_ID, stored.getDefaultProviderId());
        assertEquals(Integer.valueOf(1), stored.getAutoRedirectEnabled());
        verify(configDao, never()).update(any());

        service.clearDefaultProviderIfMatches(PROVIDER_ID);
        assertNull(stored.getDefaultProviderId());
        assertEquals(0, stored.getAutoRedirectEnabled());
        verify(configDao).update(stored);
    }

    @Test
    void disableAutoRedirectIfDefaultOnlyUpdatesEnabledMatchingReferences() {
        PlatformAuthConfigDO stored = config(1, PROVIDER_ID);
        stored.setAutoRedirectEnabled(0);
        when(configDao.lock()).thenReturn(stored);

        service.disableAutoRedirectIfDefault(null);
        service.disableAutoRedirectIfDefault(99L);
        service.disableAutoRedirectIfDefault(PROVIDER_ID);
        verify(configDao, never()).update(any());

        stored.setAutoRedirectEnabled(1);
        service.disableAutoRedirectIfDefault(PROVIDER_ID);
        assertEquals(0, stored.getAutoRedirectEnabled());
        verify(configDao).update(stored);
    }

    @Test
    void lockLoginConfigurationLocksRowAndRethrowsUnrecoverableDuplicateRace() {
        PlatformAuthConfigDO stored = config(1, null);
        when(configDao.lock()).thenReturn(stored);
        service.lockLoginConfiguration();
        verify(configDao).lock();

        when(configDao.lock()).thenReturn(null);
        when(configDao.insert(any())).thenThrow(new DuplicateKeyException("race"));
        assertThrows(DuplicateKeyException.class, () -> service.lockLoginConfiguration());
    }

    @Test
    void defaultProviderValidationRejectsUnknownProtocolAndMissingIdp() {
        when(configDao.lock()).thenReturn(config(1, null));
        FederationConnectionDO unknown = connection(1);
        unknown.setProtocol("UNKNOWN");
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(unknown);
        BizException protocolError =
                assertThrows(BizException.class, () -> service.setDefaultProvider(PROVIDER_ID));
        assertEquals("36002", protocolError.getCode());

        FederationConnectionDO nullProtocol = connection(1);
        nullProtocol.setProtocol(null);
        when(connectionDao.findById(PROVIDER_ID)).thenReturn(nullProtocol);
        assertThrows(BizException.class, () -> service.setDefaultProvider(PROVIDER_ID));

        when(connectionDao.findById(PROVIDER_ID)).thenReturn(connection(1));
        when(idpDao.findById(IDP_ID)).thenReturn(null);
        assertThrows(BizException.class, () -> service.setDefaultProvider(PROVIDER_ID));
    }

    private static PlatformAuthConfigDO config(Integer registrationEnabled, Long defaultProviderId) {
        PlatformAuthConfigDO config = new PlatformAuthConfigDO();
        config.setId(PlatformAuthConfigDO.SINGLETON_ID);
        config.setRegistrationEnabled(registrationEnabled);
        config.setDefaultProviderId(defaultProviderId);
        return config;
    }

    private static FederationConnectionDO connection(int enabled) {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(PROVIDER_ID);
        connection.setIdpId(IDP_ID);
        connection.setEnabled(enabled);
        connection.setProtocol("OIDC");
        return connection;
    }

    private static FederationIdpDO idp(int enabled) {
        FederationIdpDO idp = new FederationIdpDO();
        idp.setId(IDP_ID);
        idp.setEnabled(enabled);
        return idp;
    }
}
