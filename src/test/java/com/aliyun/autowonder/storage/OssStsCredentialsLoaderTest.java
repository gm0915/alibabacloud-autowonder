package com.aliyun.autowonder.storage;

import com.aliyuncs.DefaultAcsClient;
import com.aliyuncs.http.MethodType;
import com.aliyuncs.http.ProtocolType;
import com.aliyuncs.sts.model.v20150401.AssumeRoleRequest;
import com.aliyuncs.sts.model.v20150401.AssumeRoleResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OssStsCredentialsLoaderTest {
    @Test void globalHttpsRequestHasBoundedTimeoutsAndConfiguredSession() throws Exception {
        var client = mock(DefaultAcsClient.class); var settings = new OssProperties.Sts();
        settings.setRoleArn("acs:ram::123456789:role/test-presign");
        var response = new AssumeRoleResponse(); var credentials = new AssumeRoleResponse.Credentials();
        credentials.setAccessKeyId("temporary-id"); credentials.setAccessKeySecret("temporary-secret");
        credentials.setSecurityToken("temporary-token"); credentials.setExpiration("2026-12-10T02:00:00Z");
        response.setCredentials(credentials); when(client.getAcsResponse(any(AssumeRoleRequest.class))).thenReturn(response);
        try (var loader = new OssStsCredentialsLoader(client, settings)) {
            var result = loader.load(); assertEquals("temporary-token", result.securityToken());
            assertEquals(Instant.parse("2026-12-10T02:00:00Z"), result.expiration());
            var capture = ArgumentCaptor.forClass(AssumeRoleRequest.class); verify(client).getAcsResponse(capture.capture());
            var request = capture.getValue(); assertEquals("sts.aliyuncs.com", request.getSysProductDomain().getDomainName());
            assertEquals(ProtocolType.HTTPS, request.getSysProtocol()); assertEquals(MethodType.POST, request.getSysMethod());
            assertEquals(3000, request.getSysConnectTimeout()); assertEquals(5000, request.getSysReadTimeout());
            assertEquals(7200L, request.getDurationSeconds()); assertEquals("autowonder-presign", request.getRoleSessionName());
            assertEquals(settings.getRoleArn(), request.getRoleArn()); verify(client).setAutoRetry(false); verify(client).setMaxRetryNumber(0);
        }
        verify(client).shutdown();
    }

    @Test void remoteErrorsDoNotLeakCredentialsInExceptionChain() throws Exception {
        var client = mock(DefaultAcsClient.class);
        when(client.getAcsResponse(any(AssumeRoleRequest.class))).thenThrow(new com.aliyuncs.exceptions.ClientException("Denied", "secret-token-url"));
        try (var loader = new OssStsCredentialsLoader(client, new OssProperties.Sts())) {
            var error = assertThrows(IllegalStateException.class, loader::load);
            assertFalse(error.toString().contains("secret-token")); assertNull(error.getCause());
        }
    }

    @Test void sanitizedPermissionDiagnosticsSurviveThePresignerBoundary() throws Exception {
        var client = mock(DefaultAcsClient.class);
        var remote = new com.aliyuncs.exceptions.ClientException("NoPermission", "secret-token-url");
        remote.setRequestId("11111111-2222-3333-4444-555555555555");
        when(client.getAcsResponse(any(AssumeRoleRequest.class))).thenThrow(remote);
        var loader = new OssStsCredentialsLoader(client, new OssProperties.Sts());
        try (var signer = new OssStsPresigner("https://oss-cn-beijing.aliyuncs.com", loader, java.time.Clock.systemUTC())) {
            var error = assertThrows(IllegalStateException.class,
                    () -> signer.sign(new com.aliyun.oss.model.GeneratePresignedUrlRequest("bucket", "key"), java.time.Duration.ofMinutes(10)));
            assertTrue(error.getMessage().contains("NoPermission"));
            assertTrue(error.getMessage().contains("11111111-2222-3333-4444-555555555555"));
            assertFalse(error.getMessage().contains("secret-token-url")); assertNull(error.getCause());
        }
    }

    @Test void missingErrorCodeAndUntrustedRequestIdStillProduceSafeDiagnostics() throws Exception {
        var client = mock(DefaultAcsClient.class);
        var remote = new com.aliyuncs.exceptions.ClientException((String) null, "secret-response-body");
        remote.setRequestId("https://example.com/?security-token=secret-token");
        when(client.getAcsResponse(any(AssumeRoleRequest.class))).thenThrow(remote);
        try (var loader = new OssStsCredentialsLoader(client, new OssProperties.Sts())) {
            var error = assertThrows(IllegalStateException.class, loader::load);
            assertTrue(error.getMessage().contains("AssumeRoleError"));
            assertFalse(error.getMessage().contains("secret"));
            assertFalse(error.getMessage().contains("requestId=")); assertNull(error.getCause());
        }
    }
}
