package com.aliyun.autowonder.storage;

import com.aliyuncs.DefaultAcsClient;
import com.aliyuncs.http.HttpClientConfig;
import com.aliyuncs.http.MethodType;
import com.aliyuncs.http.ProtocolType;
import com.aliyuncs.profile.DefaultProfile;
import com.aliyuncs.sts.model.v20150401.AssumeRoleRequest;
import java.time.Instant;
import java.util.Set;

/** Dedicated source-AK client: never uses the ambient credential chain or a regional default endpoint. */
final class OssStsCredentialsLoader implements OssStsPresigner.Loader {
    private static final Set<String> SAFE_ERROR_CODES = Set.of("NoPermission", "AccessDenied", "Forbidden",
            "Forbidden.RAM", "InvalidAccessKeyId", "InvalidAccessKeyId.NotFound", "InvalidSecurityToken.Expired",
            "InvalidParameter", "InvalidParameter.DurationSeconds", "InvalidParameter.RoleArn",
            "InvalidParameter.RoleSessionName", "InvalidParameter.PolicyGrammar", "InvalidRole.NotFound",
            "InvalidRoleArn", "InvalidIdentityType", "EntityNotExist.Role", "Throttling", "Throttling.User",
            "ServiceUnavailable", "InternalError");
    private final DefaultAcsClient client;
    private final String endpoint;
    private final String roleArn;
    private final String roleSessionName;
    private final int durationSeconds;

    OssStsCredentialsLoader(OssProperties properties) {
        this(createClient(properties), properties.getPresign().getSts());
    }

    OssStsCredentialsLoader(DefaultAcsClient client, OssProperties.Sts settings) {
        this.client = client; this.endpoint = settings.getEndpoint(); this.roleArn = settings.getRoleArn();
        this.roleSessionName = settings.getRoleSessionName(); this.durationSeconds = settings.getDurationSeconds();
        client.setAutoRetry(false);
        client.setMaxRetryNumber(0);
    }

    private static DefaultAcsClient createClient(OssProperties properties) {
        var profile = DefaultProfile.getProfile("cn-beijing", properties.getAccessKeyId(), properties.getAccessKeySecret());
        var http = HttpClientConfig.getDefault();
        http.setConnectionTimeoutMillis(3000); http.setReadTimeoutMillis(5000); http.setWriteTimeoutMillis(5000);
        http.setMaxRequests(1); http.setMaxRequestsPerHost(1);
        profile.setHttpClientConfig(http);
        return new DefaultAcsClient(profile);
    }

    @Override public OssStsPresigner.Credentials load() {
        var request = new AssumeRoleRequest();
        request.setSysEndpoint(endpoint); request.setSysProtocol(ProtocolType.HTTPS); request.setSysMethod(MethodType.POST);
        request.setSysConnectTimeout(3000); request.setSysReadTimeout(5000);
        request.setRoleArn(roleArn); request.setRoleSessionName(roleSessionName); request.setDurationSeconds((long) durationSeconds);
        try {
            var response = client.getAcsResponse(request);
            var credentials = response.getCredentials();
            return new OssStsPresigner.Credentials(credentials.getAccessKeyId(), credentials.getAccessKeySecret(),
                    credentials.getSecurityToken(), Instant.parse(credentials.getExpiration()));
        } catch (com.aliyuncs.exceptions.ClientException failure) {
            String suppliedCode = failure.getErrCode();
            String code = suppliedCode != null && SAFE_ERROR_CODES.contains(suppliedCode) ? suppliedCode : "AssumeRoleError";
            String requestId = failure.getRequestId();
            String diagnostic = "OSS STS AssumeRole failed code=" + code;
            if (requestId != null && requestId.matches("[A-Fa-f0-9]{8}(-[A-Fa-f0-9]{4}){3}-[A-Fa-f0-9]{12}"))
                diagnostic += " requestId=" + requestId;
            throw new OssStsPresigner.Failure(diagnostic + "; check endpoint, source credentials, role trust and session duration");
        } catch (Exception failure) {
            throw new OssStsPresigner.Failure("OSS STS AssumeRole returned an invalid credential response; check STS connectivity and session duration");
        }
    }

    // Core SDK 4.6.4 uses a JVM-shared Apache HTTP transport. shutdown() deliberately
    // leaves singleton transports open for other SDK clients; their pool lives for the JVM.
    // Do not close client.getHttpClient() directly or disrupt those other clients.
    @Override public void close() { client.shutdown(); }
}
