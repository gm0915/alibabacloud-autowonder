package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.auth.session.SessionIssuanceService;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.dto.LoginResponse;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 联合登录编排：发起（生成 state 并落库一次性状态）→ 回调（适配器校验 + 建立/读取绑定，
 * 必要时自动建号）→ 换发 AW 会话。协议细节收在适配器，绑定语义收在 {@link FederatedIdentityService}，
 * 会话签发与密码登录共用 {@link SessionIssuanceService}，本类只负责流程衔接。
 */
@Service
public class FederationLoginService {
    static final String CALLBACK_PATH_PREFIX = "/api/auth/sso/";
    static final String FRONTEND_COMPLETE_PATH = "/sso/complete";

    private static final int RANDOM_BYTES = 32;
    private static final int AUTO_PROVISION_ENABLED = 1;
    private static final int BIND_EXISTING_ENABLED = 1;

    private final FederationRegistryService registryService;
    private final FederatedIdentityService identityService;
    private final FederationStateStore stateStore;
    private final UserDao userDao;
    private final SessionIssuanceService sessionIssuanceService;
    private final PlatformBrandingService brandingService;
    private final FederationProperties properties;
    private final SsoAccountProvisioningService provisioningService;
    private final SsoIdentityAttributeSyncService attributeSyncService;
    private final SecureRandom random = new SecureRandom();
    private FederationSessionLinkService sessionLinks;
    private FederationAuthenticationTransaction authenticationTransaction;
    private com.aliyun.autowonder.auth.directory.DirectoryLifecycleService directoryLifecycle;

    @org.springframework.beans.factory.annotation.Autowired
    public void setDirectoryLifecycle(com.aliyun.autowonder.auth.directory.DirectoryLifecycleService service) {
        this.directoryLifecycle = service;
    }
    private com.aliyun.autowonder.auth.directory.DirectoryLoginIdentityResolver directoryIdentities;

    @org.springframework.beans.factory.annotation.Autowired
    public void setDirectoryIdentities(com.aliyun.autowonder.auth.directory.DirectoryLoginIdentityResolver resolver) {
        this.directoryIdentities = resolver;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setSessionLinks(FederationSessionLinkService sessionLinks) {
        this.sessionLinks = sessionLinks;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setAuthenticationTransaction(FederationAuthenticationTransaction transaction) {
        this.authenticationTransaction = transaction;
    }

    public FederationLoginService(FederationRegistryService registryService,
                                  FederatedIdentityService identityService,
                                  FederationStateStore stateStore,
                                  UserDao userDao,
                                  SessionIssuanceService sessionIssuanceService,
                                  PlatformBrandingService brandingService,
                                  FederationProperties properties,
                                  SsoAccountProvisioningService provisioningService,
                                  SsoIdentityAttributeSyncService attributeSyncService) {
        this.registryService = registryService;
        this.identityService = identityService;
        this.stateStore = stateStore;
        this.userDao = userDao;
        this.sessionIssuanceService = sessionIssuanceService;
        this.brandingService = brandingService;
        this.properties = properties;
        this.provisioningService = provisioningService;
        this.attributeSyncService = attributeSyncService;
    }

    /** 登录入口：返回 IdP 授权地址，浏览器直接跳转。 */
    public String startLogin(Long providerId) {
        return startLogin(providerId, null);
    }

    /** 登录入口（带站内回跳目标）：目标由调用方传入后立即校验并随 state 落库。 */
    public String startLogin(Long providerId, String returnPath) {
        return start(providerId, FederationLoginState.Purpose.LOGIN, null, returnPath);
    }

    /** 受保护的绑定发起：以当前登录用户为目标，回调时建立新绑定而不是登录。 */
    public String startBinding(Long userId, Long providerId) {
        return start(providerId, FederationLoginState.Purpose.BINDING, userId, null);
    }

    /**
     * 回调落点：state 一次性消费（校验 provider 归属）→ 适配器校验断言 →
     * 已绑定则发 LOGIN 票据；未绑定且连接开启自动建号则先建号再发 LOGIN 票据，
     * 否则发 BINDING 票据；绑定态直接完成绑定。返回值为前端完成页的相对地址。
     */
    public String handleCallback(Long providerId, Map<String, String> parameters) {
        String state = parameters == null ? null : parameters.get("state");
        FederationLoginState loginState = stateStore.consumeLoginState(state);
        if (loginState == null || loginState.getPurpose() == FederationLoginState.Purpose.LOGOUT
                || !Objects.equals(loginState.getProviderId(), providerId)) {
            throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
        }
        FederationBrowserBinding.require(loginState.getBrowserBinding());
        if (loginState.getPurpose() == FederationLoginState.Purpose.TEST_LOGIN) {
            FederationConnectionDO tested = registryService.requireConnectionForTest(providerId);
            if (!Objects.equals(tested.getAuthenticationVersion(), loginState.getConfigurationVersion())) {
                throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
            }
            if (loginState.getBindUserId() == null) throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
            ExternalIdentity verified = registryService.adapterFor(protocolOf(tested)).verifyCallback(tested,
                    new FederationCallbackContext(loginState.getRedirectUri(), parameters), stateAttributes(loginState));
            if (verified == null || verified.subject() == null || verified.subject().isBlank()
                    || !providerId.equals(verified.providerId())) {
                throw new BizException(ErrorCode.FEDERATION_ASSERTION_INVALID);
            }
            registryService.markLoginTested(providerId, loginState.getConfigurationVersion(), loginState.getBindUserId());
            return "/workspaces/branding?tab=enterprise-sso&verified=" + providerId;
        }
        FederationConnectionDO connection = registryService.requireEnabledConnection(providerId);
        requireAuthenticationVersion(loginState.getConfigurationVersion(), connection);
        ExternalIdentity identity = registryService.adapterFor(protocolOf(connection))
                .verifyCallback(connection,
                        new FederationCallbackContext(loginState.getRedirectUri(), parameters),
                        stateAttributes(loginState));
        return finishIdentity(connection, identity, loginState);
    }

    public String beginLoginTest(Long providerId, Long administratorId) {
        FederationConnectionDO connection = registryService.requireConnectionForTest(providerId);
        if (!protocolOf(connection).browserRedirect()) {
            throw FederationProtocolSettings.invalid("directory connections require a credential test");
        }
        return startConnection(connection, FederationLoginState.Purpose.TEST_LOGIN, administratorId, null);
    }

    public void testDirectoryCredentials(Long providerId, String username, String password,
                                         DirectoryCredentialAuthenticator authenticator, Long administratorId) {
        FederationConnectionDO connection = registryService.requireConnectionForTest(providerId);
        authenticator.authenticate(connection, username, password);
        registryService.markLoginTested(providerId, connection.getAuthenticationVersion(), administratorId);
    }

    /** A workbench SDK obtains only a temporary code; all identity checks remain on the server. */
    public Map<String, String> beginNativeLogin(Long providerId, String returnPath) {
        FederationConnectionDO connection = registryService.requireEnabledConnection(providerId);
        FederationProtocol protocol = protocolOf(connection);
        if (protocol != FederationProtocol.DINGTALK && protocol != FederationProtocol.FEISHU
                && protocol != FederationProtocol.WECOM) {
            throw FederationProtocolSettings.invalid("connection has no native workbench entry");
        }
        String token = randomToken();
        FederationLoginState state = new FederationLoginState();
        state.setAuthenticatedAtMillis(System.currentTimeMillis());
        state.setPurpose(FederationLoginState.Purpose.LOGIN);
        state.setProviderId(providerId);
        state.setConfigurationVersion(authenticationVersion(connection));
        state.setNativeEntry("workbench");
        state.setRedirectUri(callbackUrl(connection));
        state.setReturnPath(AuthReturnPath.sanitize(returnPath));
        state.setBrowserBinding(FederationBrowserBinding.capture(brandingService.effectivePublicBaseUrl().startsWith("https://")));
        stateStore.saveLoginState(token, state, properties.getLoginStateTtlSeconds());
        return Map.of("state", token, "clientId", connection.getClientId(),
                "tenantId", connection.getIssuer(), "protocol", protocol.name(),
                "callbackUrl", callbackUrl(connection), "scopes", connection.getScopes() == null ? "" : connection.getScopes());
    }

    /** Explicit opt-in unsolicited SAML flow; bearer assertion still passes the complete verifier and replay gate. */
    public String handleIdpInitiated(Long providerId, Map<String, String> parameters) {
        FederationConnectionDO connection = registryService.requireEnabledConnection(providerId);
        if (protocolOf(connection) != FederationProtocol.SAML2
                || !"true".equals(FederationProtocolSettings.get(connection, "samlIdpInitiatedEnabled", "false"))) {
            throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
        }
        ExternalIdentity identity = registryService.adapterFor(FederationProtocol.SAML2).verifyCallback(
                connection, new FederationCallbackContext(callbackUrl(connection), parameters),
                Map.of("idpInitiated", "true"));
        FederationLoginState state = new FederationLoginState();
        state.setAuthenticatedAtMillis(System.currentTimeMillis());
        state.setPurpose(FederationLoginState.Purpose.LOGIN);
        state.setConfigurationVersion(authenticationVersion(connection));
        return finishIdentity(connection, identity, state);
    }

    /** Directory credentials are verified against the selected enterprise connection for this request only. */
    public String authenticateDirectory(Long providerId, String username, String password, String returnPath,
                                        DirectoryCredentialAuthenticator authenticator) {
        FederationConnectionDO connection = registryService.requireEnabledConnection(providerId);
        long started = System.currentTimeMillis();
        ExternalIdentity identity = authenticator.authenticate(connection, username, password);
        FederationLoginState state = new FederationLoginState();
        state.setAuthenticatedAtMillis(started);
        state.setPurpose(FederationLoginState.Purpose.LOGIN);
        state.setConfigurationVersion(authenticationVersion(connection));
        state.setReturnPath(AuthReturnPath.sanitize(returnPath));
        return finishIdentity(connection, identity, state);
    }

    private String finishIdentity(FederationConnectionDO connection, ExternalIdentity identity,
                                  FederationLoginState loginState) {
        return inAuthenticationTransaction(() -> {
            requireAuthenticationVersion(loginState.getConfigurationVersion(), connection);
            // Global configuration lock is acquired after remote verification, before source locks.
            requireAuthenticationVersion(authenticationVersion(connection),
                    registryService.requireEnabledConnectionState(connection.getId()));
            return directoryIdentities == null ? finishIdentityLocked(connection, identity, loginState)
                    : directoryIdentities.inSourceTransaction(connection,
                            () -> finishIdentityLocked(connection, identity, loginState));
        });
    }

    private String finishIdentityLocked(FederationConnectionDO connection, ExternalIdentity identity,
                                        FederationLoginState loginState) {
        String returnPath = AuthReturnPath.sanitize(loginState.getReturnPath());
        long authenticatedAt = loginState.getAuthenticatedAtMillis() == null ? 0L : loginState.getAuthenticatedAtMillis();
        String upstreamTime = identity.sessionAttributes().get("authIssuedAt");
        if (upstreamTime != null) authenticatedAt = Math.min(authenticatedAt, Long.parseLong(upstreamTime));
        if (loginState.getPurpose() == FederationLoginState.Purpose.BINDING) {
            FederatedIdentityService.requireActiveUser(userDao.lockById(loginState.getBindUserId()));
            requireFreshAuthentication(loginState.getBindUserId(), authenticatedAt);
            identityService.createBinding(identity, loginState.getBindUserId());
            // 手动绑定同样按规则同步飞书身份；核心绑定事务已完成。
            attributeSyncService.syncFeishu(loginState.getBindUserId(), connection, identity);
            return completeUrl("?bound=1", returnPath);
        }
        FederatedIdentityDO binding = identityService.findBinding(identity);
        boolean created = false;
        if (binding != null) requireFreshAuthentication(binding.getUserId(), authenticatedAt);
        if (binding == null && directoryIdentities != null) {
            Long directoryUser = directoryIdentities.resolve(identity, connection);
            if (directoryUser != null) {
                requireFreshAuthentication(directoryUser, authenticatedAt);
                FederatedIdentityService.requireActiveUser(userDao.lockById(directoryUser));
                identityService.createBinding(identity, directoryUser);
                binding = identityService.findBinding(identity);
                if (binding == null) throw new BizException(ErrorCode.FEDERATION_IDENTITY_CONFLICT);
            }
        }
        if (binding == null && (autoProvisionEnabled(connection) || bindExistingByUsernameEnabled(connection))) {
            SsoAccountProvisioningService.ProvisionOutcome outcome = provisionAccount(identity, connection);
            binding = outcome.binding();
            created = outcome.created();
        }
        if (binding == null) {
            return completeUrl("?bind="
                    + issueTicket(connection, identity, FederationTicket.Purpose.BINDING, null, returnPath, authenticatedAt), returnPath);
        }
        if (!created) {
            // 已删除账号的绑定记录仍可能残留：必须在任何登录副作用之前确认账号仍存在且可登录，
            // 否则刷新登录时间和同步资料会把已软删除的关联身份重新激活。
            FederatedIdentityService.requireActiveUser(userDao.lockById(binding.getUserId()));
            identityService.touchLogin(binding, identity);
            // 已有账号（原绑定或按用户名匹配）按映射补齐昵称/邮箱；用户名与绑定键永不自动改写。
            attributeSyncService.syncProfile(binding.getUserId(), identity);
        }
        // 建号/绑定事务提交后再同步属性；同步失败不阻断登录。
        attributeSyncService.syncFeishu(binding.getUserId(), connection, identity);
        return completeUrl("?ticket="
                + issueTicket(connection, identity, FederationTicket.Purpose.LOGIN, binding.getUserId(), returnPath, authenticatedAt),
                returnPath);
    }

    /** 用一次性 LOGIN 票据换 AW 会话（与密码登录签发完全相同的会话）。 */
    public LoginResponse completeLogin(String ticket) {
        FederationTicket data = stateStore.consumeTicket(ticket);
        if (data == null || data.getPurpose() != FederationTicket.Purpose.LOGIN) {
            throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
        }
        FederationBrowserBinding.require(data.getBrowserBinding());
        return inAuthenticationTransaction(() -> completeLoginLocked(data));
    }

    private LoginResponse completeLoginLocked(FederationTicket data) {
        // 停用策略：票据签发后连接/IdP 被停用，未完成的登录立即失效；已签发的 AW 会话不受影响。
        requireAuthenticationVersion(data.getAuthenticationVersion(),
                registryService.requireEnabledConnectionState(data.getProviderId()));
        UserDO user = data.getUserId() == null ? null : userDao.lockById(data.getUserId());
        FederatedIdentityService.requireActiveUser(user);
        requireFreshAuthentication(data.getUserId(), data.getAuthenticatedAtMillis() == null ? 0L : data.getAuthenticatedAtMillis());
        // 企业协议认证成功：会话绑定 SSO 认证方式，平台邮箱验证门禁不适用于本次会话。
        LoginResponse response = data.getAuthenticatedAtMillis() == null
                ? sessionIssuanceService.issue(user, AuthMethod.SSO)
                : sessionIssuanceService.issue(user, AuthMethod.SSO, new java.util.Date(data.getAuthenticatedAtMillis()));
        if (sessionLinks != null) sessionLinks.link(data, response);
        return response;
    }

    /** 回调地址随连接固定：SAML 用 /acs（HTTP-POST 绑定），OIDC 用 /callback（授权码）。 */
    public String callbackUrl(FederationConnectionDO connection) {
        String suffix = protocolOf(connection) == FederationProtocol.SAML2 ? "/acs" : "/callback";
        return brandingService.effectivePublicBaseUrl() + CALLBACK_PATH_PREFIX + connection.getId() + suffix;
    }

    private SsoAccountProvisioningService.ProvisionOutcome provisionAccount(
            ExternalIdentity identity, FederationConnectionDO connection) {
        try {
            return provisioningService.provision(identity, connection);
        } catch (SsoAccountProvisioningService.ProvisionRaceException e) {
            // 并发首次登录：竞争失败方已整体回滚，改为读取胜出方建立的绑定。
            FederatedIdentityDO raced = identityService.findBinding(identity);
            if (raced == null) {
                throw new BizException(ErrorCode.FEDERATION_IDENTITY_CONFLICT);
            }
            return new SsoAccountProvisioningService.ProvisionOutcome(raced, false);
        }
    }

    private static boolean autoProvisionEnabled(FederationConnectionDO connection) {
        return Integer.valueOf(AUTO_PROVISION_ENABLED).equals(connection.getAutoProvision());
    }

    private static boolean bindExistingByUsernameEnabled(FederationConnectionDO connection) {
        return Integer.valueOf(BIND_EXISTING_ENABLED).equals(connection.getBindExistingByUsername());
    }

    private static String completeUrl(String query, String returnPath) {
        String path = FRONTEND_COMPLETE_PATH + query;
        if (returnPath == null) {
            return path;
        }
        return path + "&next=" + URLEncoder.encode(returnPath, StandardCharsets.UTF_8);
    }

    public String startWorkbenchBrowser(Long providerId, String returnPath) {
        FederationConnectionDO connection = registryService.requireEnabledConnection(providerId);
        if (protocolOf(connection) != FederationProtocol.WECOM) {
            throw FederationProtocolSettings.invalid("only WeCom uses a workbench browser redirect");
        }
        Map<String, String> settings = new LinkedHashMap<>(FederationProtocolSettings.read(connection));
        settings.put("entry", "workbench");
        connection.setProtocolConfig(com.aliyun.autowonder.json.JSON.toJSONString(settings));
        return startConnection(connection, FederationLoginState.Purpose.LOGIN, null, returnPath);
    }

    private String start(Long providerId, FederationLoginState.Purpose purpose, Long bindUserId,
                         String returnPath) {
        return startConnection(registryService.requireEnabledConnection(providerId), purpose, bindUserId, returnPath);
    }

    private String startConnection(FederationConnectionDO connection, FederationLoginState.Purpose purpose,
                                   Long bindUserId, String returnPath) {
        if (!protocolOf(connection).browserRedirect()) {
            throw new BizException(ErrorCode.FEDERATION_CONFIG_INVALID);
        }
        String callbackUrl = callbackUrl(connection);
        String state = randomToken();
        AuthorizationRedirect redirect = registryService.adapterFor(protocolOf(connection))
                .buildAuthorizationRedirect(connection, callbackUrl, state);
        FederationLoginState data = new FederationLoginState();
        data.setAuthenticatedAtMillis(System.currentTimeMillis());
        data.setBrowserBinding(FederationBrowserBinding.capture(brandingService.effectivePublicBaseUrl().startsWith("https://")));
        data.setConfigurationVersion(authenticationVersion(connection));
        data.setPurpose(purpose);
        data.setBindUserId(bindUserId);
        data.setProviderId(connection.getId());
        data.setRedirectUri(callbackUrl);
        data.setReturnPath(AuthReturnPath.sanitize(returnPath));
        data.setRequestId(redirect.stateAttributes().get("requestId"));
        data.setNonce(redirect.stateAttributes().get("nonce"));
        data.setCodeVerifier(redirect.stateAttributes().get("codeVerifier"));
        stateStore.saveLoginState(state, data, properties.getLoginStateTtlSeconds());
        return redirect.url();
    }

    private String issueTicket(FederationConnectionDO connection, ExternalIdentity identity, FederationTicket.Purpose purpose,
                               Long userId, String returnPath, long authenticatedAt) {
        FederationTicket ticket = new FederationTicket();
        ticket.setAuthenticationVersion(authenticationVersion(connection));
        ticket.setAuthenticatedAtMillis(authenticatedAt);
        ticket.setSessionAttributes(sessionLinks == null ? Map.of() : sessionLinks.protect(identity.sessionAttributes()));
        ticket.setBrowserBinding(FederationBrowserBinding.capture(brandingService.effectivePublicBaseUrl().startsWith("https://")));
        ticket.setPurpose(purpose);
        ticket.setProviderId(identity.providerId());
        ticket.setProviderName(connection == null ? null : connection.getName());
        ticket.setIssuer(identity.issuer());
        ticket.setSubject(identity.subject());
        ticket.setDisplayName(identity.displayName());
        ticket.setEmail(identity.email());
        ticket.setFeishuUserId(identity.feishuUserId());
        ticket.setReturnPath(returnPath);
        ticket.setUserId(userId);
        String value = randomToken();
        stateStore.saveTicket(value, ticket, properties.getTicketTtlSeconds());
        return value;
    }

    private static Map<String, String> stateAttributes(FederationLoginState loginState) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("requestId", loginState.getRequestId());
        attributes.put("nonce", loginState.getNonce());
        attributes.put("codeVerifier", loginState.getCodeVerifier());
        attributes.put("redirectUri", loginState.getRedirectUri());
        attributes.put("entry", loginState.getNativeEntry());
        return attributes;
    }

    private static FederationProtocol protocolOf(FederationConnectionDO connection) {
        return FederationProtocol.parse(connection.getProtocol());
    }

    /** Old Redis state without a version belongs only to an unchanged legacy configuration. */
    static void requireAuthenticationVersion(Long expected, FederationConnectionDO current) {
        if (current == null) {
            throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
        }
        long verifiedVersion = expected == null ? 0L : expected;
        if (verifiedVersion != authenticationVersion(current)) {
            throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
        }
    }

    private static long authenticationVersion(FederationConnectionDO connection) {
        return connection.getAuthenticationVersion() == null ? 0L : connection.getAuthenticationVersion();
    }

    private <T> T inAuthenticationTransaction(java.util.function.Supplier<T> action) {
        return authenticationTransaction.execute(action);
    }

    private void requireFreshAuthentication(Long userId, long authenticatedAt) {
        if (directoryLifecycle != null && (directoryLifecycle.isSuspended(userId)
                || directoryLifecycle.revoked(userId, new java.util.Date(authenticatedAt)))) {
            throw new BizException(ErrorCode.FEDERATION_ACCOUNT_DISABLED);
        }
    }

    private String randomToken() {
        byte[] bytes = new byte[RANDOM_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
