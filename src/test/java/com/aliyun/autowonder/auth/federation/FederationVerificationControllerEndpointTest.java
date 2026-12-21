package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

class FederationVerificationControllerEndpointTest {
    private final SystemAdminService admin = mock(SystemAdminService.class);
    private final FederationRegistryService registry = mock(FederationRegistryService.class);
    private final FederationLoginService login = mock(FederationLoginService.class);
    private final DirectoryCredentialAuthenticator directory =
            mock(DirectoryCredentialAuthenticator.class);
    private final FederationVerificationController controller =
            new FederationVerificationController(admin, registry, login, directory);

    @BeforeEach
    void setUp() {
        AutoWonderContext.get().setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void testLoginIsAdminGatedAndReturnsRedirect() {
        when(login.beginLoginTest(7L, 42L)).thenReturn("https://aw.test/login-test");

        Result<Map<String, String>> result = controller.testLogin(7L);

        assertEquals(Map.of("redirectUrl", "https://aw.test/login-test"), result.getData());
        verify(admin).requireSystemAdmin(42L, "验证 SSO 登录方式", "access.admin.federation_denied");
        verify(login).beginLoginTest(7L, 42L);
    }

    @Test
    void testCredentialsDelegatesAndReportsVerificationState() {
        FederationConnectionDO verified = connection(7L, 7L);
        when(registry.requireConnection(7L)).thenReturn(verified);

        Result<FederationVerificationController.Verification> result =
                controller.testCredentials(
                        7L, new FederationVerificationController.Credentials("alice", "secret"));

        assertEquals(new FederationVerificationController.Verification(7L, 7L, true), result.getData());
        verify(admin).requireSystemAdmin(42L, "验证 SSO 登录方式", "access.admin.federation_denied");
        verify(login).testDirectoryCredentials(7L, "alice", "secret", directory, 42L);

        FederationConnectionDO stale = connection(7L, 6L);
        when(registry.requireConnection(7L)).thenReturn(stale);
        Result<FederationVerificationController.Verification> staleResult =
                controller.testCredentials(
                        7L, new FederationVerificationController.Credentials("bob", "pw"));
        assertEquals(
                new FederationVerificationController.Verification(7L, 6L, false),
                staleResult.getData());
        verify(login).testDirectoryCredentials(7L, "bob", "pw", directory, 42L);
    }

    @Test
    void verificationHandlesNullUnauthenticatedAndTestedVersions() {
        FederationConnectionDO none = connection(null, null);
        FederationConnectionDO untested = connection(7L, null);
        FederationConnectionDO tested = connection(7L, 7L);
        when(registry.requireConnection(7L)).thenReturn(none, untested, tested);

        FederationVerificationController.Verification noneResult = controller.verification(7L).getData();
        assertNull(noneResult.authenticationVersion());
        assertFalse(noneResult.verified());
        FederationVerificationController.Verification untestedResult =
                controller.verification(7L).getData();
        assertEquals(7L, untestedResult.authenticationVersion());
        assertNull(untestedResult.testedVersion());
        assertFalse(untestedResult.verified());
        assertEquals(
                new FederationVerificationController.Verification(7L, 7L, true),
                controller.verification(7L).getData());
        verify(admin, times(3))
                .requireSystemAdmin(42L, "验证 SSO 登录方式", "access.admin.federation_denied");
    }

    @Test
    void endpointsAreAdminGatedBeforeAnyRegistryOrLoginAccess() {
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(admin)
                .requireSystemAdmin(42L, "验证 SSO 登录方式", "access.admin.federation_denied");

        assertThrows(BizException.class, () -> controller.testLogin(7L));
        assertThrows(
                BizException.class,
                () ->
                        controller.testCredentials(
                                7L,
                                new FederationVerificationController.Credentials(
                                        "alice", "secret")));
        assertThrows(BizException.class, () -> controller.verification(7L));

        verifyNoInteractions(registry, login, directory);
    }

    private static FederationConnectionDO connection(Long authenticationVersion, Long testedVersion) {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setAuthenticationVersion(authenticationVersion);
        connection.setTestedVersion(testedVersion);
        return connection;
    }
}
