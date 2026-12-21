package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.directory.DirectorySourceDao;
import com.aliyun.autowonder.auth.federation.dto.UpdateConnectionRequest;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FederationVerificationGuardTest {
    private final FederationConnectionDao connections = mock(FederationConnectionDao.class);
    private final FederationIdpDao idps = mock(FederationIdpDao.class);
    private final PlatformAuthConfigService policies = mock(PlatformAuthConfigService.class);
    private final FederationRegistryService service = new FederationRegistryService(
            idps, connections, mock(FederatedIdentityDao.class), mock(DirectorySourceDao.class), mock(SecretCrypto.class),
            List.of(), policies);
    private FederationConnectionDO connection;

    @BeforeEach
    void setup() {
        connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setIdpId(3L);
        connection.setName("existing");
        connection.setProtocol("OIDC");
        connection.setIssuer("https://id.example.com");
        connection.setOidcAuthorizeUrl("https://id.example.com/authorize");
        connection.setOidcTokenUrl("https://id.example.com/token");
        connection.setOidcJwksUrl("https://id.example.com/keys");
        connection.setClientId("app");
        connection.setClientSecret("encrypted");
        connection.setVersion(4L);
        connection.setAuthenticationVersion(7L);
        connection.setTestedVersion(7L);
        connection.setVerificationRequired(1);
        connection.setEnabled(0);
        FederationIdpDO idp = new FederationIdpDO();
        idp.setId(3L);
        idp.setEnabled(1);
        when(connections.findById(7L)).thenReturn(connection);
        when(connections.updateVersioned(any())).thenReturn(1);
        when(idps.findById(3L)).thenReturn(idp);
        when(policies.allowPasswordLogin()).thenReturn(true);
    }

    @Test
    void successfulTestCanEnableTheSameAuthenticationConfiguration() {
        UpdateConnectionRequest update = new UpdateConnectionRequest();
        update.setExpectedVersion(4L);
        update.setEnabled(1);
        service.updateConnection(7L, update);
        assertEquals(1, connection.getEnabled());
        assertEquals(7L, connection.getAuthenticationVersion());
    }

    @Test
    void securityChangeDisablesTheConnectionAndInvalidatesPreviousProof() {
        connection.setEnabled(1);
        UpdateConnectionRequest update = new UpdateConnectionRequest();
        update.setExpectedVersion(4L);
        update.setIssuer("https://new.example.com");
        service.updateConnection(7L, update);
        assertEquals(0, connection.getEnabled());
        assertEquals(8L, connection.getAuthenticationVersion());
        assertNull(connection.getTestedVersion());
    }

    @Test
    void renameRetainsTestAndExistingConnectionAvailability() {
        connection.setEnabled(1);
        UpdateConnectionRequest update = new UpdateConnectionRequest();
        update.setName("renamed");
        update.setExpectedVersion(4L);
        service.updateConnection(7L, update);
        assertEquals(1, connection.getEnabled());
        assertEquals(7L, connection.getAuthenticationVersion());
        assertEquals(7L, connection.getTestedVersion());
    }

    @Test
    void staleTestCannotMarkAnotherConfigurationAsVerified() {
        when(connections.markLoginTested(7L, 6L)).thenReturn(0);
        BizException error = assertThrows(BizException.class, () -> service.markLoginTested(7L, 6L, 9L));
        assertEquals("10409", error.getCode());
        verify(connections, never()).recordAudit(anyLong(), any(), anyString(), any());
    }
}
